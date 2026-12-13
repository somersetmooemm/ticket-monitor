package app;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitUntilState;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * store.anypass.jp/resale-list: единый список перепродаж по всем концертам
 * (сейчас около 3500 лотов, по 20 на страницу). Обходим весь список,
 * переходя по ссылке "＞" (она сохраняет параметр t, фиксирующий выборку).
 * Каждый лот сам содержит артиста, тур, префектуру, площадку, дату и время,
 * поэтому события строятся из самих лотов.
 * Цена за 1 билет в JPY.
 */
public class AnypassScraper {

    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger(AnypassScraper.class);

    static final String LIST_URL = "https://store.anypass.jp/resale-list";

    private static final String SITE = "anypass";
    private static final String COUNTRY = "Япония";
    private static final String CURRENCY = "JPY";

    private static final int OPEN_RETRIES = 3;
    private static final int MAX_PAGES = 400;
    private static final long PAGE_DELAY_MS = 400;

    private static final String[] MONTHS = {
            "янв", "фев", "марта", "апр", "мая", "июн",
            "июл", "авг", "сен", "окт", "ноя", "дек"
    };

    private static final String PREFECTURES = String.join("|",
            "北海道", "青森県", "岩手県", "宮城県", "秋田県", "山形県", "福島県",
            "茨城県", "栃木県", "群馬県", "埼玉県", "千葉県", "東京都", "神奈川県",
            "新潟県", "富山県", "石川県", "福井県", "山梨県", "長野県", "岐阜県",
            "静岡県", "愛知県", "三重県", "滋賀県", "京都府", "大阪府", "兵庫県",
            "奈良県", "和歌山県", "鳥取県", "島根県", "岡山県", "広島県", "山口県",
            "徳島県", "香川県", "愛媛県", "高知県", "福岡県", "佐賀県", "長崎県",
            "熊本県", "大分県", "宮崎県", "鹿児島県", "沖縄県"
    );

    /**
     * Пример текста карточки:
     * BIGBANG BIGBANG 2026-2027 WORLD TOUR < XX : COSMOS > IN JAPAN 愛知県
     * バンテリンドーム ナゴヤ(Vantelin Dome Nagoya) 2026/12/06 15:00 / 17:00
     * S指定席 × 2枚 バラ購入不可 ¥23,000/1枚
     */
    private static final Pattern LISTING = Pattern.compile(
            "^(.+?) (\\d{4})/(\\d{2})/(\\d{2})"
            + "(?: (\\d{1,2}:\\d{2})(?: / (\\d{1,2}:\\d{2}))?)?"
            + " (.+?) ?[×✕] ?(\\d+)枚(.*?)¥([\\d,]+)/1枚");

    private static final Pattern PREF_SPLIT =
            Pattern.compile("^(.*?) (" + PREFECTURES + ") (.+)$");

    private static final Pattern LOT_ID =
            Pattern.compile("/resale/(\\d+)(?:[/?#]|$)");

    private static final Pattern PAGE_PARAM =
            Pattern.compile("[?&]page=(\\d+)");

    private static final String NO_PARTIAL = "バラ購入不可";

    /**
     * Ждём, пока карточки наполнятся: на странице столько же знаков "¥",
     * сколько ссылок на лоты. Либо счётчик "出品数" (он есть и при 0 лотов).
     */
    private static final String READY_JS = """
            () => {
                const links = [...document.querySelectorAll('a[href*="/resale/"]')];
                const text = document.body.innerText || '';
                if (links.length === 0) {
                    return text.includes('出品数');
                }
                return (text.match(/¥/g) || []).length >= links.length;
            }
            """;

    /**
     * Для каждой ссылки на лот возвращает [href, текст карточки, HTML карточки].
     * Если у самой ссылки нет текста с ценой (ссылка-накладка), поднимаемся
     * к родителю, пока он содержит не больше одного лота.
     */
    private static final String LISTINGS_JS = """
            els => els.map(a => {
                const distinct = el => new Set(
                    [...el.querySelectorAll('a[href*="/resale/"]')]
                        .map(x => x.href.split('?')[0])
                ).size;
                const read = el => (el.innerText || '').trim()
                    || (el.textContent || '').trim();
                let node = a;
                let text = read(a);
                while (!text.includes('¥')
                       && node.parentElement
                       && node.parentElement !== document.body
                       && distinct(node.parentElement) <= 1) {
                    node = node.parentElement;
                    text = read(node);
                }
                return [a.href, text, (node.outerHTML || '').slice(0, 800)];
            })
            """;

    private static final String NEXT_URL_JS = """
            () => {
                const a = [...document.querySelectorAll('a[href]')].find(x => {
                    const t = (x.getAttribute('aria-label') || x.textContent || '').trim();
                    const isNext = /^(＞|>|›|»|→|次へ|next)$/i.test(t) || x.rel === 'next';
                    return isNext && /[?&]page=\\d+/.test(x.href);
                });
                return a ? a.href : null;
            }
            """;

    private static final String EXPECTED_TOTAL_JS = """
            () => {
                const m = (document.body.innerText || '')
                    .match(/出品数[：:]\\s*([\\d,]+)\\s*件/);
                return m ? m[1] : null;
            }
            """;

    /**
     * Разобранная карточка лота.
     */
    record Listing(
            String label,
            String prefecture,
            String venue,
            int year,
            int month,
            int day,
            String openTime,
            String startTime,
            String seat,
            int qty,
            boolean partialAllowed,
            double price
    ) {
    }

    private record PageResult(int onPage, int invalid) {
    }

    // ------------------------------------------------------------------
    // Обход списка
    // ------------------------------------------------------------------

    /**
     * Собирает все лоты со всех страниц списка.
     * При обрыве после частичного сбора бросает
     * {@link TixxaScraper.PartialScrapeException} с собранными лотами.
     */
    public List<Lot> scrape(Page page) {

        Map<String, Lot> lots = new LinkedHashMap<>();
        Map<String, Event> events = new HashMap<>();
        Set<String> visited = new HashSet<>();

        String url = LIST_URL;
        int pagesRead = 0;
        int expected = -1;
        boolean finished = false;

        try {

            for (int p = 1; p <= MAX_PAGES; p++) {

                if (!visited.add(url)) {
                    throw new IllegalStateException(
                            "anypass: пагинация зациклилась на " + url
                    );
                }

                if (!openPage(page, url)) {
                    throw new IllegalStateException(
                            "anypass: не удалось открыть страницу " + p
                            + "; прочитано " + pagesRead
                            + ", лотов " + lots.size()
                    );
                }

                if (p == 1) {
                    expected = expectedTotal(page);
                }

                int before = lots.size();

                PageResult res = collect(page, events, lots, p);

                if (res.invalid() > 0) {
                    throw new IllegalStateException("anypass: не разобрано лотов на странице %d: %d".formatted(p, res.invalid()));
                }

                if (res.onPage() == 0) {

                    if (p == 1) {

                        if (expected == 0) {
                            LOG.info("anypass.empty");
                            return List.of();
                        }

                        throw new IllegalStateException("anypass: на первой странице нет лотов (ожидалось " + expected + ")");
                    }

                    LOG.info("anypass.pagination.end page={} reason=empty-page", p);

                    finished = true;
                    break;
                }

                pagesRead = p;

                int added = lots.size() - before;

                LOG.info(
                        "anypass.page page={} onPage={} added={} total={} expected={}",
                        p, res.onPage(), added, lots.size(), expected
                );

                if (p > 1 && added == 0) {
                    throw new IllegalStateException(
                            "anypass: страница " + p
                            + " не дала новых лотов; сбор неполный"
                    );
                }

                String next = nextPageUrl(page);

                if (next == null) {

                    LOG.info(
                            "anypass.pagination.end page={} reason=no-next-link",
                            p
                    );

                    finished = true;
                    break;
                }

                url = next;

                page.waitForTimeout(PAGE_DELAY_MS);
            }

            if (!finished) {
                throw new IllegalStateException(
                        "anypass: превышен лимит страниц " + MAX_PAGES
                );
            }

        } catch (RuntimeException ex) {

            if (lots.isEmpty()) {
                throw ex;
            }

            List<Lot> partial = new ArrayList<>(lots.values());

            LOG.error(
                    "anypass.partial collected={} reason={}",
                    partial.size(),
                    ex.toString()
            );

            throw new TixxaScraper.PartialScrapeException(
                    "Неполная выгрузка anypass: " + partial.size()
                    + " лотов. " + ex.getMessage(),
                    ex,
                    partial
            );
        }

        if (expected >= 0 && expected != lots.size()) {
            LOG.warn(
                    "anypass.total.mismatch expected={} collected={}",
                    expected, lots.size()
            );
        }

        LOG.info(
                "anypass.complete pages={} lots={} events={} expected={}",
                pagesRead, lots.size(), events.size(), expected
        );

        return new ArrayList<>(lots.values());
    }

    private PageResult collect(
            Page page,
            Map<String, Event> events,
            Map<String, Lot> lots,
            int pageNumber
    ) {

        Object res = page.evalOnSelectorAll(
                "a[href*='/resale/']",
                LISTINGS_JS
        );

        Set<String> seen = new HashSet<>();
        int invalid = 0;
        boolean dumped = false;

        for (Object o : (List<?>) res) {

            List<?> r = (List<?>) o;

            String href = String.valueOf(r.get(0));

            String id;

            try {
                id = lotIdFromHref(href);
            } catch (IllegalArgumentException ex) {
                continue;
            }

            if (!seen.add(id)) {
                continue;
            }

            String text = normalize(String.valueOf(r.get(1)));

            Listing listing;

            try {
                listing = parseListing(text);
            } catch (IllegalArgumentException ex) {

                // подробности только для первого битого лота на странице
                if (!dumped) {

                    dumped = true;

                    LOG.warn(
                            "anypass.invalidListing page={} href={} text={} html={}",
                            pageNumber,
                            href,
                            text.substring(0, Math.min(text.length(), 300)),
                            String.valueOf(r.get(2)).replaceAll("\\s+", " ")
                    );
                }

                invalid++;
                continue;
            }

            String name = eventName(listing);
            String date = eventDate(listing);

            Event ev = events.computeIfAbsent(
                    name + "|" + date,
                    k -> new Event(
                            SITE, name, listing.prefecture(), COUNTRY, date, LIST_URL
                    )
            );

            lots.putIfAbsent("anypass:" + id, toLot(ev, href, listing));
        }

        return new PageResult(seen.size(), invalid);
    }

    private boolean openPage(Page page, String url) {
        for (int attempt = 1; attempt <= OPEN_RETRIES; attempt++) {
            LOG.info("anypass.navigation page={} attempt={}/{}", pageNumber(url), attempt, OPEN_RETRIES);

            try {
                page.navigate(url, new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(30_000));
                if (waitForListing(page)) {
                    return true;
                }
                throw new IllegalStateException("список не появился");
            } catch (Exception ex) {
                LOG.warn("anypass.navigation.failed page={} attempt={} reason={}", pageNumber(url), attempt, shortReason(ex));
                page.waitForTimeout(1000L * attempt);
            }
        }

        LOG.error("anypass.navigation.exhausted page={}", pageNumber(url));

        return false;
    }

    /**
     * Ожидание наполнения карточек. Таймаут не фатален: дальше разбор сам
     * решит, есть ли на странице нормальные лоты.
     */
    private boolean waitForListing(Page page) {
        try {
            page.waitForFunction(
                    READY_JS,
                    null,
                    new Page.WaitForFunctionOptions().setTimeout(10_000)
            );
            return true;
        } catch (Exception ex) {
            LOG.warn("anypass.listing.wait.failed url={} reason={}",
                    page.url(), shortReason(ex));
            try {
                page.screenshot(new Page.ScreenshotOptions()
                        .setPath(java.nio.file.Paths.get(
                                "target/debug/anypass-" + System.currentTimeMillis() + ".png"))
                        .setFullPage(true));
                // если ссылки на лоты есть, разбор сам проверит карточки
                return page.locator("a[href*='/resale/']").count() > 0;
            } catch (Exception debugEx) {
                LOG.warn("anypass.debug.failed reason={}", shortReason(debugEx));
                return false;
            }
        }
    }

    private String nextPageUrl(Page page) {

        Object res = page.evaluate(NEXT_URL_JS);

        return res == null ? null : String.valueOf(res);
    }

    private int expectedTotal(Page page) {

        try {
            Object res = page.evaluate(EXPECTED_TOTAL_JS);

            if (res == null) {
                return -1;
            }

            return Integer.parseInt(String.valueOf(res).replace(",", ""));

        } catch (Exception ex) {
            LOG.warn("anypass.expected.failed reason={}", shortReason(ex));
            return -1;
        }
    }

    // ------------------------------------------------------------------
    // Разбор
    // ------------------------------------------------------------------

    static String normalize(String text) {
        return text.replaceAll("[\\s\\u00a0\\u3000]+", " ").strip();
    }

    static String lotIdFromHref(String href) {

        Matcher m = LOT_ID.matcher(href);

        if (!m.find()) {
            throw new IllegalArgumentException(
                    "Ссылка не относится к лоту: " + href
            );
        }

        return m.group(1);
    }

    static int pageNumber(String url) {

        Matcher m = PAGE_PARAM.matcher(url);

        return m.find() ? Integer.parseInt(m.group(1)) : 1;
    }

    static Listing parseListing(String text) {

        Matcher m = LISTING.matcher(normalize(text));

        if (!m.find()) {
            throw new IllegalArgumentException(
                    "Не удалось разобрать лот: " + text
            );
        }

        int month = Integer.parseInt(m.group(3));

        if (month < 1 || month > 12) {
            throw new IllegalArgumentException(
                    "Некорректный месяц в лоте: " + text
            );
        }

        String head = m.group(1).strip();
        String label = head;
        String prefecture = "";
        String venue = "";

        Matcher pm = PREF_SPLIT.matcher(head);

        if (pm.matches()) {
            label = pm.group(1).strip();
            prefecture = pm.group(2);
            venue = pm.group(3).strip();
        }

        // "15:00 / 17:00" = сбор / начало; одно время = и то и другое
        String first = m.group(5);
        String second = m.group(6);

        String openTime = first;
        String startTime = second != null ? second : first;

        return new Listing(
                label,
                prefecture,
                venue,
                Integer.parseInt(m.group(2)),
                month,
                Integer.parseInt(m.group(4)),
                openTime,
                startTime,
                m.group(7).strip(),
                Integer.parseInt(m.group(8)),
                !m.group(9).contains(NO_PARTIAL),
                Double.parseDouble(m.group(10).replace(",", ""))
        );
    }

    /**
     * В карточке артист стоит перед названием тура, а название тура обычно
     * начинается с имени артиста ("Da-iCE Da-iCE DAY HALL ..."): убираем повтор.
     */
    static String stripArtistPrefix(String label) {

        int idx = label.indexOf(' ');

        while (idx > 0) {

            String prefix = label.substring(0, idx);

            if (label.startsWith(prefix + " " + prefix)) {
                return label.substring(idx + 1);
            }

            idx = label.indexOf(' ', idx + 1);
        }

        return label;
    }

    static String eventName(Listing l) {

        String title = stripArtistPrefix(l.label());

        return l.venue().isEmpty() ? title : title + " @ " + l.venue();
    }

    static String eventDate(Listing l) {

        String date = l.day() + " " + MONTHS[l.month() - 1];

        return l.startTime() == null ? date : date + " " + l.startTime();
    }

    static Lot toLot(Event ev, String href, Listing l) {

        return new Lot(
                ev,
                "anypass:" + lotIdFromHref(href),
                l.partialAllowed() ? "" : "только весь лот",
                l.qty(),
                l.seat(),
                l.price(),
                CURRENCY,
                null,
                null,
                href
        );
    }

    private static String shortReason(Exception ex) {

        String message = ex.getMessage();

        if (message == null) {
            return ex.getClass().getSimpleName();
        }

        String firstLine = message.split("\\R", 2)[0];

        return ex.getClass().getSimpleName()
               + ": "
               + firstLine.substring(0, Math.min(firstLine.length(), 350));
    }
}
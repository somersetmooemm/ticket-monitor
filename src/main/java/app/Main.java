package app;

import com.microsoft.playwright.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

public class Main {

    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger(Main.class);

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    static boolean tooManyFailures(int total, int failed) {

        if (total <= 0) {
            throw new IllegalArgumentException(
                    "Количество событий должно быть положительным"
            );
        }

        if (failed < 0 || failed > total) {
            throw new IllegalArgumentException(
                    "Некорректное количество ошибок"
            );
        }

        return (long) failed * 4 >= total;
    }

    /**
     * Японский сайт открываем с японской локалью, остальные с en-US.
     */
    static String localeFor(String platform) {
        return "anypass".equals(platform) ? "ja-JP" : "en-US";
    }

    public static void main(String[] args) throws Exception {

        List<Event> events = EventsLoader.load();

        LOG.info("run.start events={}", events.size());

        if (events.isEmpty()) {
            throw new IllegalStateException(
                    "Список событий пуст: не обновляем таблицу"
            );
        }

        SheetsWriter sheets = new SheetsWriter();

        List<Lot> all = new ArrayList<>();
        Set<String> failed = new HashSet<>();
        List<String[]> errors = new ArrayList<>();

        try (Playwright pw = Playwright.create()) {

            Browser browser = pw.chromium().launch(
                    new BrowserType.LaunchOptions()
                            .setHeadless(true)
            );

            TixxaScraper tixxa = new TixxaScraper();
            TixbayScraper tixbay = new TixbayScraper();
            AnypassScraper anypass = new AnypassScraper();

            for (Event e : events) {

                String label = e.name()
                               + " " + e.city()
                               + " " + e.date()
                               + " [" + e.platform() + "]";

                BrowserContext ctx = browser.newContext(
                        new Browser.NewContextOptions()
                                .setUserAgent(UA)
                                .setLocale(localeFor(e.platform()))
                                .setViewportSize(1400, 1000)
                );

                try {

                    Page page = ctx.newPage();

                    List<Lot> lots = switch (e.platform()) {
                        case "tixxa" -> tixxa.scrape(page, e);
                        case "tixbay" -> tixbay.scrape(page, e);
                        case "anypass" -> anypass.scrape(page);
                        default -> throw new IllegalArgumentException(
                                "Неизвестная площадка: " + e.platform()
                        );
                    };

                    if (lots.isEmpty()) {
                        throw new IllegalStateException(
                                "Парсер вернул 0 лотов: данные не подтверждены"
                        );
                    }

                    LOG.info(
                            "event.ok label={} count={}",
                            label,
                            lots.size()
                    );

                    all.addAll(lots);

                } catch (TixxaScraper.PartialScrapeException ex) {

                    List<Lot> partial = ex.getPartialLots();

                    all.addAll(partial);

                    failed.add(e.url());

                    errors.add(new String[]{
                            label,
                            "НЕ ПРОВЕРЕНО: " + ex.getMessage()
                    });

                    LOG.warn(
                            "event.partial label={} savedLots={} reason={}",
                            label,
                            partial.size(),
                            ex.getMessage()
                    );

                } catch (Exception ex) {

                    LOG.error(
                            "event.failed label={} reason={}",
                            label,
                            ex.toString()
                    );

                    failed.add(e.url());

                    errors.add(new String[]{
                            label,
                            String.valueOf(ex.getMessage())
                    });

                } finally {
                    ctx.close();
                }

                Thread.sleep(
                        2000 + ThreadLocalRandom.current().nextInt(3000)
                );
            }

            browser.close();
        }

        LOG.info(
                "run.scraping.complete collected={} failed={} total={}",
                all.size(),
                failed.size(),
                events.size()
        );

        sheets.write(all, failed, errors);

        LOG.info(
                "run.end collected={} failed={} total={}",
                all.size(),
                errors.size(),
                events.size()
        );

        // Запуск считается неуспешным, если не собралась
        // четверть событий и больше.
        if (tooManyFailures(events.size(), failed.size())) {
            System.exit(1);
        }
    }
}
package app;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.WaitUntilState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Помощник: по ссылке activityDetail показывает название, текст страницы
 * и все найденные eventId (из ссылок и JSON-ответов), чтобы собрать строки
 * для events.csv.
 *
 * Запуск (ссылки или голые activityId через пробел, по умолчанию 214255 и 214375):
 *   mvn -B compile exec:java -Dexec.mainClass=app.TixbayDiscover
 *   mvn -B compile exec:java -Dexec.mainClass=app.TixbayDiscover -Dexec.args="214255 214375"
 */
public class TixbayDiscover {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final Pattern EVENT_ID =
            Pattern.compile("\"eventId\"\\s*:\\s*\"?(\\d+)\"?");

    private static final Pattern HREF_EVENT_ID =
            Pattern.compile("eventId=(\\d+)");

    public static void main(String[] args) {

        List<String> ids = new ArrayList<>(List.of("214255", "214375"));

        if (args.length > 0) {
            ids.clear();
            for (String a : args) {
                Matcher m = Pattern.compile("activityId=(\\d+)").matcher(a);
                ids.add(m.find() ? m.group(1) : a.strip());
            }
        }

        try (Playwright pw = Playwright.create()) {

            Browser browser = pw.chromium().launch(
                    new BrowserType.LaunchOptions().setHeadless(true)
            );

            for (String id : ids) {
                discover(browser, id);
            }

            browser.close();
        }
    }

    private static void discover(Browser browser, String activityId) {

        System.out.println();
        System.out.println("==================================================");
        System.out.println("activityId=" + activityId);

        BrowserContext ctx = browser.newContext(
                new Browser.NewContextOptions()
                        .setUserAgent(UA)
                        .setLocale("en-US")
                        .setViewportSize(1400, 1000)
        );

        try {

            Page page = ctx.newPage();

            List<Response> responses = new ArrayList<>();

            page.onResponse(r -> {
                if (r.headers().getOrDefault("content-type", "").contains("json")) {
                    responses.add(r);
                }
            });

            page.navigate(
                    "https://tixbay.com/activityDetail?activityId=" + activityId
                    + "&language=en&channel=share",
                    new Page.NavigateOptions()
                            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                            .setTimeout(60_000)
            );

            page.waitForTimeout(3000);

            System.out.println("title: " + page.title());

            String text = String.valueOf(
                    page.evaluate("() => document.body.innerText || ''")
            ).replaceAll("\\s+", " ").strip();

            System.out.println("--- текст страницы (до 1500 символов) ---");
            System.out.println(text.substring(0, Math.min(text.length(), 1500)));

            // eventId из ссылок на странице
            Map<String, String> found = new LinkedHashMap<>();

            Object hrefs = page.evalOnSelectorAll(
                    "a[href]", "els => els.map(e => e.href)"
            );

            for (Object o : (List<?>) hrefs) {
                Matcher m = HREF_EVENT_ID.matcher(String.valueOf(o));
                if (m.find()) {
                    found.putIfAbsent(m.group(1), "ссылка: " + o);
                }
            }

            // eventId из JSON-ответов, с контекстом вокруг (там обычно дата/название)
            System.out.println("--- JSON-ответов: " + responses.size() + " ---");

            for (Response r : responses) {

                String body;

                try {
                    body = r.text();
                } catch (Exception ex) {
                    continue;
                }

                if (!body.contains("eventId")) {
                    continue;
                }

                System.out.println("json: " + r.url());

                Matcher m = EVENT_ID.matcher(body);

                while (m.find()) {

                    int from = Math.max(0, m.start() - 150);
                    int to = Math.min(body.length(), m.end() + 250);

                    found.putIfAbsent(
                            m.group(1),
                            "json: " + body.substring(from, to).replaceAll("\\s+", " ")
                    );
                }
            }

            System.out.println("--- найденные eventId: " + found.size() + " ---");

            for (Map.Entry<String, String> e : found.entrySet()) {

                System.out.println(
                        "https://tixbay.com/seat?activityId=" + activityId
                        + "&eventId=" + e.getKey()
                );

                System.out.println("    " + e.getValue());
            }

            if (found.isEmpty()) {
                System.out.println(
                        "eventId не найдены: откройте страницу в браузере, "
                        + "выберите дату и пришлите ссылку вида seat?activityId=...&eventId=..."
                );
            }

        } finally {
            ctx.close();
        }
    }
}

package app.debug;

import app.AnypassScraper;
import app.Lot;
import app.TixxaScraper;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Отдельный запуск anypass без Main и без Google Sheets.
 *
 * Запуск:
 *   mvn -B compile exec:java -Dexec.mainClass=app.AnypassDebug
 * С видимым браузером:
 *   mvn -B compile exec:java -Dexec.mainClass=app.AnypassDebug -Dexec.args="--show"
 *
 * Все лоты пишутся в anypass-lots.txt (по одному на строку, формат toString()).
 */
public class AnypassDebug {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final int PREVIEW = 15;

    public static void main(String[] args) throws Exception {

        boolean show = List.of(args).contains("--show");

        List<Lot> lots;
        boolean partial = false;

        try (Playwright pw = Playwright.create()) {

            Browser browser = pw.chromium().launch(
                    new BrowserType.LaunchOptions()
                            .setHeadless(!show)
                            .setSlowMo(show ? 200 : 0)
            );

            BrowserContext ctx = browser.newContext(
                    new Browser.NewContextOptions()
                            .setUserAgent(UA)
                            .setLocale("ja-JP")
                            .setViewportSize(1400, 1000)
            );

            Page page = ctx.newPage();

            long started = System.currentTimeMillis();

            try {
                lots = new AnypassScraper().scrape(page);
            } catch (TixxaScraper.PartialScrapeException ex) {
                partial = true;
                lots = ex.getPartialLots();
                System.out.println("ЧАСТИЧНАЯ ВЫГРУЗКА: " + ex.getMessage());
            }

            System.out.println(
                    "Время: " + (System.currentTimeMillis() - started) / 1000 + " с"
            );

            ctx.close();
            browser.close();
        }

        System.out.println("Статус: " + (partial ? "неполно" : "ок"));
        System.out.println("Лотов: " + lots.size());

        System.out.println("--- первые " + Math.min(PREVIEW, lots.size()) + " лотов ---");
        lots.stream().limit(PREVIEW).forEach(System.out::println);

        Path out = Path.of("anypass-lots.txt");

        Files.writeString(
                out,
                lots.stream().map(Lot::toString).collect(Collectors.joining("\n"))
        );

        System.out.println("Все лоты записаны в " + out.toAbsolutePath());
    }
}

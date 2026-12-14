package app;

import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.sheets.v4.Sheets;
import com.google.api.services.sheets.v4.SheetsScopes;
import com.google.api.services.sheets.v4.model.ValueRange;
import com.google.auth.http.HttpCredentialsAdapter;
import com.google.auth.oauth2.GoogleCredentials;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

public class SheetsWriter {

    private static final org.apache.logging.log4j.Logger LOG = org.apache.logging.log4j.LogManager.getLogger(SheetsWriter.class);
    static final String MANAGER = "Предложения для менеджера";
    static final String CLIENTS = "Предложения для клиента";
    private static final List<Object> CLIENT_HEADER = List.of("Название концерта", "Страна", "Дата", "Сектор", "Количество", "Итоговая стоимость за 1 шт. (₽)");
    private static final List<Object> HEADER = List.of("Концерт", "Город", "Дата", "Площадка", "Категория", "Кол-во", "Место", "Цена за 1 шт.", "Валюта", "Итоговая стоимость за 1 шт. (₽)", "Макс. мест подряд", "Можно взять рядом (шт.)", "Ссылка", "Обновлено", "ID лота", "ID события");
    private static final String HK_SPREADSHEET_ID = "10UMDANNOFQfw9-exozhlRUH8TaF3qb3H_zI14DJUrHU";
    private static final long HK_DISCOUNT = 32_000 - 10_000;

    private final Sheets sheets;
    private final String id;
    private final ZoneId zone;
    private final DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public SheetsWriter() throws Exception {
        String json = System.getenv("GOOGLE_CREDENTIALS_JSON");
        id = System.getenv("SPREADSHEET_ID");
        if (json == null || json.isBlank() || id == null || id.isBlank()) {
            throw new IllegalStateException("Не заданы GOOGLE_CREDENTIALS_JSON и SPREADSHEET_ID");
        }
        zone = ZoneId.of(System.getenv().getOrDefault("TIMEZONE", "Europe/Moscow"));
        GoogleCredentials creds = GoogleCredentials
                .fromStream(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)))
                .createScoped(List.of(SheetsScopes.SPREADSHEETS));
        sheets = new Sheets.Builder(GoogleNetHttpTransport.newTrustedTransport(),
                GsonFactory.getDefaultInstance(), new HttpCredentialsAdapter(creds))
                .setApplicationName("ticket-monitor").build();
    }

    /**
     * Полная замена содержимого: старые строки и статусы не используются.
     */
    public void write(List<Lot> lots, Set<String> failedEvents, List<String[]> errors) throws Exception {
        String now = ZonedDateTime.now(zone).format(fmt);
        Rates rates = Rates.fetchCbr();
        List<List<Object>> rows = prepareRows(lots, now, rates);
        List<List<Object>> clientRows = prepareClientRows(lots, rates);
        LOG.info("sheets.replace.start collected={} failedEvents={} rows={}", lots.size(), failedEvents.size(), rows.size());
        // По требованию: сначала очищаем ВСЮ вкладку, затем записываем текущую выгрузку.
        // Это две операции API: если update упадёт после clear, лист останется пустым.
        sheets.spreadsheets().values().clear(id, q(MANAGER),
                new com.google.api.services.sheets.v4.model.ClearValuesRequest()).execute();
        LOG.info("sheets.clear.complete sheet={}", MANAGER);
        sheets.spreadsheets().values().update(id, q(MANAGER) + "!A1:P" + rows.size(),
                        new ValueRange().setValues(rows))
                .setValueInputOption("RAW").execute();
        LOG.info("sheets.replace.complete currentLots={} failedEvents={}", lots.size(), failedEvents.size());

        writeClients(clientRows);
        writeHongKong(lots, rates);
    }

    /**
     * Отдельная таблица для клиентов (другой Google-документ): CLIENTS_SPREADSHEET_ID.
     * Пишем в первый лист документа (при необходимости переименовываем его в «Главная»).
     */
    private void writeClients(List<List<Object>> clientRows) throws Exception {
        String clientsId = System.getenv("CLIENTS_SPREADSHEET_ID");
        if (clientsId == null || clientsId.isBlank()) {
            // Основная таблица уже записана; падаем громко, чтобы пропуск не остался незамеченным
            throw new IllegalStateException("CLIENTS_SPREADSHEET_ID не задан: клиентская таблица не обновлена");
        }
        var first = sheets.spreadsheets().get(clientsId).setFields("sheets.properties(sheetId,title)").execute()
                .getSheets().get(0).getProperties();
        String sheet = first.getTitle();
        if (!CLIENTS.equals(sheet)) { // первый лист должен называться «Главная»
            var rename = new com.google.api.services.sheets.v4.model.Request().setUpdateSheetProperties(
                    new com.google.api.services.sheets.v4.model.UpdateSheetPropertiesRequest()
                            .setProperties(new com.google.api.services.sheets.v4.model.SheetProperties()
                                    .setSheetId(first.getSheetId()).setTitle(CLIENTS))
                            .setFields("title"));
            sheets.spreadsheets().batchUpdate(clientsId,
                    new com.google.api.services.sheets.v4.model.BatchUpdateSpreadsheetRequest()
                            .setRequests(List.of(rename))).execute();
            sheet = CLIENTS;
        }
        sheets.spreadsheets().values().clear(clientsId, q(sheet),
                new com.google.api.services.sheets.v4.model.ClearValuesRequest()).execute();
        sheets.spreadsheets().values().update(clientsId, q(sheet) + "!A1:F" + clientRows.size(),
                        new ValueRange().setValues(clientRows))
                .setValueInputOption("RAW").execute();
        LOG.info("sheets.clients.complete sheet={} rows={}", sheet, clientRows.size() - 1);
    }

    /**
     * Данные для клиентской таблицы: концерт, страна, дата, сектор, количество, итоговая стоимость одного билета с комиссией.
     */
    static List<List<Object>> prepareClientRows(List<Lot> lots, Rates rates) {
        List<List<Object>> rows = new ArrayList<>();
        for (Lot l : lots) {
            rows.add(new ArrayList<>(Arrays.asList(l.event().name(), l.event().country(), l.event().date(), l.place(),
                    l.qty(), Cost.totalRub(l, rates))));
        }
        rows.sort(Comparator.comparing((List<Object> r) -> String.valueOf(r.get(0)))
                .thenComparing(r -> String.valueOf(r.get(1)))
                .thenComparing(r -> String.valueOf(r.get(2)))
                .thenComparing(r -> String.valueOf(r.get(3)))
                .thenComparingLong(r -> r.get(5) instanceof Long t ? t : Long.MAX_VALUE));
        List<List<Object>> out = new ArrayList<>();
        out.add(CLIENT_HEADER);
        out.addAll(rows);
        return out;
    }

    static List<List<Object>> prepareRows(List<Lot> lots, String now, Rates rates) {
        List<List<Object>> rows = new ArrayList<>();
        for (Lot l : lots) {
            Event e = l.event();
            rows.add(new ArrayList<>(Arrays.asList(e.name(), e.city(), e.date(), e.platform(), l.category(),
                    l.qty(), l.place(), l.price(), l.currency(), Cost.totalRub(l, rates),
                    l.maxRun() == null ? "" : l.maxRun(), l.runs() == null ? "" : l.runs(),
                    l.url(), now, l.lotId(), e.url())));
        }
        rows.sort(Comparator.comparing((List<Object> r) -> String.valueOf(r.get(0)))
                .thenComparing(r -> String.valueOf(r.get(2)))
                .thenComparing(r -> String.valueOf(r.get(4)))
                .thenComparingDouble(r -> ((Number) r.get(7)).doubleValue()));
        List<List<Object>> out = new ArrayList<>();
        out.add(HEADER);
        out.addAll(rows);
        return out;
    }

    /**
     * Создаёт лист с таким названием, если его нет в документе (иначе Sheets API отвечает «Unable to parse range»).
     */
    private void ensureSheet(String docId, String title) throws Exception {
        var all = sheets.spreadsheets().get(docId).setFields("sheets.properties.title").execute().getSheets();
        for (var sh : all) if (title.equals(sh.getProperties().getTitle())) return;
        var add = new com.google.api.services.sheets.v4.model.Request().setAddSheet(
                new com.google.api.services.sheets.v4.model.AddSheetRequest().setProperties(
                        new com.google.api.services.sheets.v4.model.SheetProperties().setTitle(title)));
        sheets.spreadsheets().batchUpdate(docId,
                new com.google.api.services.sheets.v4.model.BatchUpdateSpreadsheetRequest()
                        .setRequests(List.of(add))).execute();
        LOG.info("sheets.created sheet={}", title);
    }

    private static String q(String sheet) {
        return "'" + sheet + "'";
    }

    private void writeHongKong(List<Lot> lots, Rates rates) throws Exception {
        List<Lot> selected = lots.stream()
                .filter(l -> l.event().name().startsWith("BTS")
                             && "Гонконг".equals(l.event().city())
                             && "6 марта".equals(l.event().date()))
                .toList();

        List<List<Object>> rows = prepareClientRows(selected, rates);
        for (int i = 1; i < rows.size(); i++) { // 0 = заголовок
            if (rows.get(i).get(5) instanceof Long total) {
                rows.get(i).set(5, total - HK_DISCOUNT);
            }
        }

        String sheet = sheets.spreadsheets().get(HK_SPREADSHEET_ID)
                .setFields("sheets.properties.title").execute()
                .getSheets().get(0).getProperties().getTitle();

        sheets.spreadsheets().values().clear(HK_SPREADSHEET_ID, q(sheet),
                new com.google.api.services.sheets.v4.model.ClearValuesRequest()).execute();
        sheets.spreadsheets().values().update(HK_SPREADSHEET_ID, q(sheet) + "!A1:F" + rows.size(),
                        new ValueRange().setValues(rows))
                .setValueInputOption("RAW").execute();
        LOG.info("sheets.hongkong.complete rows={}", rows.size() - 1);
    }
}
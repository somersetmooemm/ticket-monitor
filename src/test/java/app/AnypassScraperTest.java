package app;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AnypassScraperTest {

    private static final String BIGBANG =
            "BIGBANG BIGBANG 2026-2027 WORLD TOUR < XX : COSMOS > IN JAPAN 愛知県 "
            + "バンテリンドーム ナゴヤ(Vantelin Dome Nagoya) 2026/12/06 15:00 / 17:00 "
            + "S指定席 × 2枚 バラ購入不可 ¥23,000/1枚";

    private static final String ARENA =
            "BIGBANG BIGBANG 2026-2027 WORLD TOUR < XX : COSMOS > IN JAPAN 愛知県 "
            + "バンテリンドーム ナゴヤ(Vantelin Dome Nagoya) 2026/12/05 15:00 / 17:00 "
            + "S指定席(ARENA SEAT) × 1枚 ¥30,000/1枚";

    private static final String HREF =
            "https://store.anypass.jp/resale/419203/?t=eyJjaXBoZXIiOiJmYWI0In0=";

    private static final Event EVENT = new Event(
            "anypass", "BIGBANG", "愛知県", "Япония", "6 дек 17:00", AnypassScraper.LIST_URL);

    // ------------------------------------------------------------------

    @Nested
    class ParseListing {

        @Test
        void parsesLotWithoutPartialPurchase() {
            AnypassScraper.Listing l = AnypassScraper.parseListing(BIGBANG);

            assertAll(
                    () -> assertEquals(
                            "BIGBANG BIGBANG 2026-2027 WORLD TOUR < XX : COSMOS > IN JAPAN",
                            l.label()),
                    () -> assertEquals("愛知県", l.prefecture()),
                    () -> assertEquals("バンテリンドーム ナゴヤ(Vantelin Dome Nagoya)", l.venue()),
                    () -> assertEquals(2026, l.year()),
                    () -> assertEquals(12, l.month()),
                    () -> assertEquals(6, l.day()),
                    () -> assertEquals("15:00", l.openTime()),
                    () -> assertEquals("17:00", l.startTime()),
                    () -> assertEquals("S指定席", l.seat()),
                    () -> assertEquals(2, l.qty()),
                    () -> assertFalse(l.partialAllowed()),
                    () -> assertEquals(23000.0, l.price(), 0.001)
            );
        }

        @Test
        void parsesLotWithPartialPurchaseAndBracketsInSeat() {
            AnypassScraper.Listing l = AnypassScraper.parseListing(ARENA);

            assertAll(
                    () -> assertEquals("S指定席(ARENA SEAT)", l.seat()),
                    () -> assertEquals(1, l.qty()),
                    () -> assertTrue(l.partialAllowed()),
                    () -> assertEquals(30000.0, l.price(), 0.001),
                    () -> assertEquals(5, l.day())
            );
        }

        @Test
        void parsesSeatTypeWithAnnotationPrefix() {
            String text = "BIGBANG BIGBANG 2026-2027 WORLD TOUR 愛知県 ドーム "
                          + "2026/12/06 15:00 / 17:00 注釈付A指定席 × 1枚 ¥16,500/1枚";

            assertEquals("注釈付A指定席", AnypassScraper.parseListing(text).seat());
        }

        @Test
        void singleTimeIsBothOpenAndStart() {
            String text = "MAZZEL MAZZEL 2nd Fan Meeting 福岡県 ホール "
                          + "2026/12/07 19:00 A席 × 2枚 ¥8,000/1枚";

            AnypassScraper.Listing l = AnypassScraper.parseListing(text);

            assertAll(
                    () -> assertEquals("19:00", l.openTime()),
                    () -> assertEquals("19:00", l.startTime())
            );
        }

        @Test
        void listingWithoutTimeIsAccepted() {
            String text = "MAZZEL MAZZEL 2nd Fan Meeting 福岡県 ホール "
                          + "2026/12/07 A席 × 2枚 ¥8,000/1枚";

            AnypassScraper.Listing l = AnypassScraper.parseListing(text);

            assertAll(
                    () -> assertNull(l.startTime()),
                    () -> assertEquals("A席", l.seat()),
                    () -> assertEquals(7, l.day())
            );
        }

        @Test
        void listingWithoutKnownPrefectureKeepsWholeHeadAsLabel() {
            String text = "Some Artist Some Tour Overseas Arena "
                          + "2026/12/07 19:00 A席 × 2枚 ¥8,000/1枚";

            AnypassScraper.Listing l = AnypassScraper.parseListing(text);

            assertAll(
                    () -> assertEquals("Some Artist Some Tour Overseas Arena", l.label()),
                    () -> assertEquals("", l.prefecture()),
                    () -> assertEquals("", l.venue())
            );
        }

        @Test
        void tokyoAndHokkaidoAndKyotoPrefecturesAreRecognized() {
            for (String pref : new String[]{"東京都", "北海道", "京都府", "大阪府"}) {

                String text = "Da-iCE Da-iCE DAY HALL " + pref + " ホール "
                              + "2026/12/10 18:30 S席 × 1枚 ¥10,000/1枚";

                assertEquals(pref, AnypassScraper.parseListing(text).prefecture());
            }
        }

        @Test
        void trailingTextAfterPriceIsIgnored() {
            AnypassScraper.Listing l = AnypassScraper.parseListing(BIGBANG + " 購入手続き中");

            assertEquals(23000.0, l.price(), 0.001);
        }

        @Test
        void normalizesNewlinesAndNoBreakSpaces() {
            String messy = BIGBANG.replace(" ", "\n  ").replace("S指定席", "S指定席\u00a0");

            AnypassScraper.Listing l = AnypassScraper.parseListing(messy);

            assertAll(
                    () -> assertEquals("S指定席", l.seat()),
                    () -> assertEquals(2, l.qty()),
                    () -> assertEquals(23000.0, l.price(), 0.001)
            );
        }

        @Test
        void priceWithoutThousandsSeparator() {
            String text = "Da-iCE Da-iCE DAY HALL 千葉県 ホール "
                          + "2026/12/10 18:30 S席 × 1枚 ¥900/1枚";

            assertEquals(900.0, AnypassScraper.parseListing(text).price(), 0.001);
        }

        @Test
        void unexpectedTextIsRejected() {
            assertThrows(IllegalArgumentException.class,
                    () -> AnypassScraper.parseListing("unexpected DOM"));
            assertThrows(IllegalArgumentException.class,
                    () -> AnypassScraper.parseListing(""));
        }

        @Test
        void listingWithoutPriceIsRejected() {
            assertThrows(IllegalArgumentException.class,
                    () -> AnypassScraper.parseListing(
                            "Da-iCE Da-iCE DAY HALL 千葉県 ホール 2026/12/10 18:30 S席 × 1枚"));
        }

        @Test
        void impossibleMonthIsRejected() {
            assertThrows(IllegalArgumentException.class,
                    () -> AnypassScraper.parseListing(
                            "Da-iCE Da-iCE DAY HALL 千葉県 ホール "
                            + "2026/13/10 18:30 S席 × 1枚 ¥900/1枚"));
        }
    }

    // ------------------------------------------------------------------

    @Nested
    class EventMapping {

        @Test
        void stripsRepeatedArtistName() {
            assertEquals(
                    "BIGBANG 2026-2027 WORLD TOUR < XX : COSMOS > IN JAPAN",
                    AnypassScraper.stripArtistPrefix(
                            "BIGBANG BIGBANG 2026-2027 WORLD TOUR < XX : COSMOS > IN JAPAN"));
            assertEquals(
                    "Da-iCE DAY HALL PHASE 2026 Side A",
                    AnypassScraper.stripArtistPrefix("Da-iCE Da-iCE DAY HALL PHASE 2026 Side A"));
            assertEquals(
                    "MAZZEL 2nd Fan Meeting -Play at the MUZEUM Vol.2-",
                    AnypassScraper.stripArtistPrefix(
                            "MAZZEL MAZZEL 2nd Fan Meeting -Play at the MUZEUM Vol.2-"));
        }

        @Test
        void stripsMultiWordArtistName() {
            assertEquals(
                    "Natural Lag “Turning Point” -Replay & Talk-",
                    AnypassScraper.stripArtistPrefix(
                            "Natural Lag Natural Lag “Turning Point” -Replay & Talk-"));
        }

        @Test
        void keepsLabelWithoutRepeatedArtist() {
            assertEquals("Some Tour 2026", AnypassScraper.stripArtistPrefix("Some Tour 2026"));
            assertEquals("Solo", AnypassScraper.stripArtistPrefix("Solo"));
            assertEquals("", AnypassScraper.stripArtistPrefix(""));
        }

        @Test
        void eventNameContainsVenue() {
            AnypassScraper.Listing l = AnypassScraper.parseListing(BIGBANG);

            assertEquals(
                    "BIGBANG 2026-2027 WORLD TOUR < XX : COSMOS > IN JAPAN"
                    + " @ バンテリンドーム ナゴヤ(Vantelin Dome Nagoya)",
                    AnypassScraper.eventName(l));
        }

        @Test
        void sameTourDifferentDateOrTimeGivesDifferentEvents() {
            String lateShow = "MAZZEL MAZZEL 2nd Fan Meeting 福岡県 ホール "
                              + "2026/12/07 19:00 A席 × 2枚 ¥8,000/1枚";
            String earlyShow = "MAZZEL MAZZEL 2nd Fan Meeting 福岡県 ホール "
                               + "2026/12/07 15:00 A席 × 2枚 ¥8,000/1枚";

            assertNotEquals(
                    AnypassScraper.eventDate(AnypassScraper.parseListing(lateShow)),
                    AnypassScraper.eventDate(AnypassScraper.parseListing(earlyShow)));
        }

        @Test
        void eventDateUsesStartTime() {
            assertEquals("6 дек 17:00",
                    AnypassScraper.eventDate(AnypassScraper.parseListing(BIGBANG)));
        }

        @Test
        void eventDateWithoutTime() {
            String text = "MAZZEL MAZZEL 2nd Fan Meeting 福岡県 ホール "
                          + "2026/03/04 A席 × 2枚 ¥8,000/1枚";

            assertEquals("4 марта",
                    AnypassScraper.eventDate(AnypassScraper.parseListing(text)));
        }

        @Test
        void januaryAndDecemberLabels() {
            String jan = "Da-iCE Da-iCE DAY HALL 千葉県 ホール 2027/01/16 18:30 S席 × 1枚 ¥900/1枚";

            assertEquals("16 янв 18:30",
                    AnypassScraper.eventDate(AnypassScraper.parseListing(jan)));
        }
    }

    // ------------------------------------------------------------------

    @Nested
    class LotMapping {

        @Test
        void mapsListingToLot() {
            Lot lot = AnypassScraper.toLot(EVENT, HREF, AnypassScraper.parseListing(BIGBANG));

            assertAll(
                    () -> assertEquals("anypass:419203", lot.lotId()),
                    () -> assertEquals(2, lot.qty()),
                    () -> assertEquals(23000.0, lot.price(), 0.001),
                    () -> assertEquals("JPY", lot.currency()),
                    () -> assertEquals("только весь лот", lot.category()),
                    () -> assertNull(lot.maxRun())
            );
        }

        @Test
        void partialPurchaseLotHasEmptyCategory() {
            Lot lot = AnypassScraper.toLot(EVENT, HREF, AnypassScraper.parseListing(ARENA));

            assertEquals("", lot.category());
        }

        @Test
        void extractsLotIdFromHref() {
            assertEquals("419203", AnypassScraper.lotIdFromHref(HREF));
            assertEquals("9829",
                    AnypassScraper.lotIdFromHref("https://store.anypass.jp/resale/9829/"));
            assertEquals("9829",
                    AnypassScraper.lotIdFromHref("https://store.anypass.jp/resale/9829"));
        }

        @Test
        void listAndOtherLinksAreNotLots() {
            assertThrows(IllegalArgumentException.class,
                    () -> AnypassScraper.lotIdFromHref(
                            "https://store.anypass.jp/resale-list?page=2"));
            assertThrows(IllegalArgumentException.class,
                    () -> AnypassScraper.lotIdFromHref(
                            "https://store.anypass.jp/user-resale-list"));
            assertThrows(IllegalArgumentException.class,
                    () -> AnypassScraper.lotIdFromHref("https://store.anypass.jp/login"));
        }
    }

    // ------------------------------------------------------------------

    @Test
    void pageNumberIsTakenFromQuery() {
        assertEquals(1, AnypassScraper.pageNumber(AnypassScraper.LIST_URL));
        assertEquals(2, AnypassScraper.pageNumber(
                "https://store.anypass.jp/resale-list?t=1795909158&page=2"));
        assertEquals(176, AnypassScraper.pageNumber(
                "https://store.anypass.jp/resale-list?page=176&t=1795909158"));
    }
}
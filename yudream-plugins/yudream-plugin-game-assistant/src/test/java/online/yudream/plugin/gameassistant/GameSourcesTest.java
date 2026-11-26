package online.yudream.plugin.gameassistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.plugin.gameassistant.application.*;
import online.yudream.plugin.gameassistant.domain.*;
import online.yudream.plugin.gameassistant.infrastructure.GameJsonClient;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class GameSourcesTest {
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-02T20:00:00Z"), ZoneOffset.UTC);
    static JsonNode json(String value) { try { return new ObjectMapper().readTree(value); } catch (Exception error) { throw new AssertionError(error); } }
    static JsonNode details() { return json("""
            {"1245620":{"success":true,"data":{"name":"艾尔登法环","is_free":false,
              "price_overview":{"currency":"CNY","initial":29800,"final":14900,"discount_percent":50},
              "release_date":{"date":"2022 年 2 月 25 日","coming_soon":false},"developers":["FromSoftware"],"publishers":["Bandai Namco"],"short_description":"开放世界动作角色扮演游戏"}}}
            """); }
    static JsonNode history() { return json("""
            {"status":"ok","result":{"lowest_info":{"price":"99.99","date":"2026-08-01"},"lowest_info_v2":{"currency":"CNY"},
             "prices":[{"date":"2026-08-10","price":"298","currency":"CNY","discount":0},
             {"date":"2026-08-01","price":"99.99","currency":"CNY","discount":66}]}}
            """); }
    static GameJsonClient steamClient() {
        return uri -> {
            if (uri.getPath().contains("storesearch")) return json("{\"items\":[{\"id\":1245620,\"name\":\"艾尔登法环\",\"type\":\"app\"}]}");
            if (uri.getPath().contains("appdetails")) return details();
            if (uri.getPath().contains("history")) return history();
            if (uri.getPath().contains("GetNumberOfCurrentPlayers")) return json("{\"response\":{\"result\":1,\"player_count\":62000}}");
            throw new IllegalStateException("unavailable");
        };
    }

    @Test void nameLookupCombinesOfficialPriceAndHeyboxHistoryWithoutLosingDecimalPrecision() {
        var result = new SteamGameService(steamClient(), CLOCK).query("艾尔登法环", "summary", "国区");
        assertEquals("1245620", result.data().get("appId"));
        assertEquals("149", result.data().get("currentPrice"));
        assertEquals("99.99", result.data().get("historicalLow"));
        assertTrue(result.text().contains("高 49.01 CNY"));
        assertTrue(result.text().contains("store.steampowered.com/app/1245620/"));
    }
    @Test void historyFailureKeepsOfficialPriceAndDoesNotInventALow() {
        GameJsonClient client = uri -> { if (uri.getPath().contains("history")) throw new IllegalStateException("source down"); return steamClient().get(uri); };
        var result = new SteamGameService(client, CLOCK).query("1245620", "summary", "CN");
        assertEquals("149", result.data().get("currentPrice")); assertFalse(result.data().containsKey("historicalLow"));
        assertTrue(result.text().contains("未提供史低"));
    }
    @Test void missingSteamDataNeverTurnsAHistoricalPriceIntoACurrentQuote() {
        GameJsonClient client = uri -> { if (uri.getPath().contains("appdetails")) throw new IllegalStateException(); return steamClient().get(uri); };
        var result = new SteamGameService(client, CLOCK).query("1245620", "history", "CN");
        assertFalse(result.data().containsKey("currentPrice")); assertEquals("99.99", result.data().get("historicalLow"));
        assertTrue(result.text().contains("历史价格点推导"));
    }
    @Test void ambiguousNamesReturnChoicesWithoutSilentlyChoosingTheFirstGame() {
        AtomicInteger requests = new AtomicInteger();
        GameJsonClient client = uri -> { requests.incrementAndGet(); return json("{\"items\":[{\"id\":10,\"name\":\"Game One\"},{\"id\":20,\"name\":\"Game Two\"}]}"); };
        var result = new SteamGameService(client, CLOCK).query("Game", "summary", "CN");
        assertTrue(result.data().containsKey("candidates")); assertFalse(result.data().containsKey("appId")); assertEquals(1, requests.get());
    }
    @Test void infoProvidesRealOnlineCountAndSharesTheQueryCache() {
        AtomicInteger requests = new AtomicInteger();
        GameJsonClient client = uri -> { requests.incrementAndGet(); return steamClient().get(uri); };
        var service = new SteamGameService(client, CLOCK);
        var first = service.query("1245620", "info", "CN");
        var second = service.query("1245620", "info", "CN");
        assertEquals(62000L, first.data().get("onlinePlayers")); assertSame(first, second); assertEquals(2, requests.get());
    }
    @Test void regionRankingUsesRmbValuesAndRejectsInvalidEntries() {
        GameJsonClient client = uri -> uri.getPath().contains("global_prices") ? json("""
            {"status":"ok","result":{"prices":[{"cc":"US","name":"美国","current":"120.15"},
              {"cc":"CN","name":"中国","current":"149"},{"cc":"US","current":"1"},{"cc":"JP","current":"NaN"}]}}
            """) : steamClient().get(uri);
        var result = new SteamGameService(client, CLOCK).query("1245620", "regions", "CN");
        @SuppressWarnings("unchecked") var ranked = (List<Map<String, String>>) result.data().get("regions");
        assertEquals(2, ranked.size()); assertEquals("US", ranked.getFirst().get("country")); assertEquals("120.15", ranked.getFirst().get("priceCny"));
    }

    static JsonNode epicPayload(String extra) { return json("""
        {"data":{"Catalog":{"searchStore":{"elements":[
        {"namespace":"n","id":"free","title":"Free Game","productSlug":"free-game","price":{"totalPrice":{"discountPrice":0}},
         "promotions":{"promotionalOffers":[{"promotionalOffers":[{"startDate":"2026-11-01T20:00:00Z","endDate":"2026-11-08T20:00:00Z","discountSetting":{"discountPercentage":0}}]}]}},
        {"namespace":"n","id":"paid","title":"Paid Discount","price":{"totalPrice":{"discountPrice":100}},
         "promotions":{"promotionalOffers":[{"promotionalOffers":[{"startDate":"2026-11-01T20:00:00Z","endDate":"2026-11-08T20:00:00Z","discountSetting":{"discountPercentage":0}}]}]}},
        {"namespace":"n","id":"future","title":"Next Game","productSlug":"next-game",
         "promotions":{"upcomingPromotionalOffers":[{"promotionalOffers":[{"startDate":"2026-11-08T20:00:00Z","endDate":"2026-11-15T20:00:00Z","discountSetting":{"discountPercentage":0}}]}]}}
        %s]}}}}
        """.formatted(extra)); }
    @Test void epicSeparatesCurrentAndUpcomingAndNeverTreatsPaidDiscountsAsFree() {
        var service = new EpicFreeGameService(uri -> epicPayload(""), CLOCK);
        var result = service.query("CN", true);
        assertTrue(result.text().contains("正在免费：Free Game")); assertTrue(result.text().contains("即将免费：Next Game"));
        assertFalse(result.text().contains("Paid Discount")); assertFalse(service.query("CN", false).text().contains("Next Game"));
    }
    @Test void epicRejectsMalformedResponsesAndExpiredOffers() {
        var service = new EpicFreeGameService(uri -> json("{}"), CLOCK);
        assertThrows(IllegalStateException.class, () -> service.query("CN", true));
        var expired = new EpicFreeGameService(uri -> epicPayload(""), Clock.fixed(Instant.parse("2026-11-15T20:00:00Z"), ZoneOffset.UTC));
        assertTrue(expired.query("CN", true).text().contains("没有可确认"));
    }
    @Test void epicCacheRefreshesAtPromotionBoundariesEvenWhenUpcomingIsHidden() {
        Instant boundary = Instant.parse("2026-11-08T20:00:00Z");
        var now = new AtomicReference<>(boundary.minusSeconds(30));
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var payload = new AtomicReference<>(epicPayload(""));
        var requests = new AtomicInteger();
        var service = new EpicFreeGameService(uri -> { requests.incrementAndGet(); return payload.get(); }, clock);
        assertTrue(service.query("CN", false).text().contains("正在免费：Free Game"));
        now.set(boundary);
        payload.set(json("""
            {"data":{"Catalog":{"searchStore":{"elements":[
              {"namespace":"n","id":"future","title":"Next Game","productSlug":"next-game","price":{"totalPrice":{"discountPrice":0}},
               "promotions":{"promotionalOffers":[{"promotionalOffers":[{"startDate":"2026-11-08T20:00:00Z","endDate":"2026-11-15T20:00:00Z","discountSetting":{"discountPercentage":0}}]}]}}
            ]}}}}
            """));
        var changed = service.query("CN", false);
        assertEquals(2, requests.get());
        assertTrue(changed.text().contains("正在免费：Next Game"));
        assertFalse(changed.text().contains("正在免费：Free Game"));
    }
    @Test void interruptedSteamQueryDoesNotContinueFetchingOptionalData() {
        var requests = new AtomicInteger();
        GameJsonClient client = uri -> { requests.incrementAndGet(); Thread.currentThread().interrupt(); throw new IllegalStateException("cancelled"); };
        try {
            assertThrows(IllegalStateException.class, () -> new SteamGameService(client, CLOCK).query("1245620", "summary", "CN"));
            assertEquals(1, requests.get());
        } finally { Thread.interrupted(); }
    }
}

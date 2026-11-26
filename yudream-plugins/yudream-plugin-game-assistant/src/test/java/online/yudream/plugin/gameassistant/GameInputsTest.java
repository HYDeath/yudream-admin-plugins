package online.yudream.plugin.gameassistant;

import online.yudream.plugin.gameassistant.domain.*;
import online.yudream.plugin.gameassistant.application.GameDeliveryService;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class GameInputsTest {
    @Test void numericGameNamesAndInternalHyphensAreNotMisreadAsIdsOrFlags() {
        assertEquals("", GameInputs.appId("Battlefield 2042"));
        var command = GameDeliveryService.parseCommand(List.of("-US", "Half-Life", "2"), "CN", false);
        assertEquals("Half-Life 2", command.game()); assertEquals("US", command.country());
        assertEquals("-US Game", GameDeliveryService.parseCommand(List.of("--", "-US", "Game"), "CN", false).game());
    }
    @Test void idsStayStringsAndOnlyTrustedGameUrlsAreAccepted() {
        assertEquals("1245620", GameInputs.appId("https://store.steampowered.com/app/1245620/ELDEN_RING/?l=schinese"));
        assertEquals("1245620", GameInputs.appId("https://www.xiaoheihe.cn/app/topic/game/pc/1245620"));
        assertEquals("1245620", GameInputs.appId("steam_appid=1245620"));
        for (String url : List.of("https://store.steampowered.com.evil/app/1245620/", "https://user@store.steampowered.com/app/10/", "http://127.0.0.1/app/10/", "https://xiaoheihe.cn/app/bbs/link/123", "https://store.steampowered.com:444/app/10/"))
            assertThrows(IllegalArgumentException.class, () -> GameInputs.appId(url));
    }
    @Test void linkExtractionRecognizesEscapedQqCardsWithoutAcceptingLookalikeHosts() {
        assertEquals("1245620", GameDeliveryService.extractAppId("{\"jumpUrl\":\"https:\\/\\/www.xiaoheihe.cn\\/app\\/topic\\/game\\/pc\\/1245620\"}"));
        assertEquals("", GameDeliveryService.extractAppId("https://www.xiaoheihe.cn.evil/app/topic/game/pc/1245620"));
        assertEquals("", GameDeliveryService.extractAppId("https://store.steampowered.com/app/123456789012345"));
    }
    @Test void regionsAndModesAreValidatedBeforeNetworkAccess() {
        assertEquals("JP", GameInputs.country("日本")); assertEquals("GB", GameInputs.country("UK"));
        assertEquals("info", GameInputs.mode("detailed-info"));
        assertThrows(IllegalArgumentException.class, () -> GameInputs.country("ZZ"));
        assertThrows(IllegalArgumentException.class, () -> GameInputs.mode("execute"));
        assertThrows(IllegalArgumentException.class, () -> GameInputs.text("hello\nworld", 100));
    }
    @Test void zeroIsAValidHistoricalLowAndWindowMinimumIsLabelledSeparately() {
        var explicit = PriceHistory.parse(GameSourcesTest.json("{\"lowest_info\":{\"price\":0},\"lowest_info_v2\":{\"currency\":\"CNY\"}}"));
        assertEquals(BigDecimal.ZERO, explicit.lowest()); assertTrue(explicit.explicitLowest());
        var observed = PriceHistory.parse(GameSourcesTest.json("""
            {"prices":[{"date":"2026-01-02","price":"10.5","currency":"CNY","discount":50},
              {"date":"2026-01-01","price":"20","currency":"CNY","discount":0},
              {"date":"2026-01-02","price":"10","currency":"CNY","discount":50},
              {"date":"2026-01-03","price":"20","currency":"CNY","discount":0}]}
            """));
        assertFalse(observed.explicitLowest()); assertEquals(new BigDecimal("10"), observed.lowest()); assertEquals(3, observed.points().size());
        assertEquals("2026-01-02", observed.sales().getFirst().start()); assertEquals("2026-01-03", observed.sales().getFirst().end());
    }
}

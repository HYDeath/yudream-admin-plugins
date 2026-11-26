package online.yudream.plugin.gameassistant;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.gameassistant.application.*;
import online.yudream.plugin.gameassistant.infrastructure.GameJsonClient;
import online.yudream.plugin.gameassistant.interfaces.*;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class GameInterfacesTest {
    private static final GameJsonClient NO_NETWORK = uri -> { throw new AssertionError("Input and setting gates must run before network access"); };
    private final GameSettingsService settings = new GameSettingsService(new TestDocuments());
    private final SteamGameService steam = new SteamGameService(NO_NETWORK, GameSourcesTest.CLOCK);
    private final EpicFreeGameService epic = new EpicFreeGameService(NO_NETWORK, GameSourcesTest.CLOCK);

    @Test void naturalChatCanDiscoverReadOnlyGameToolsThroughHostTriggerFiltering() {
        var context = new PluginAiExecutionContext(null, "qq", "connection", "group", "message", "CHAT", "trace",
                List.of(), List.of(GameTools.STEAM, GameTools.EPIC));
        var descriptors = List.of(GameTools.steam(steam, settings).descriptor(), GameTools.epic(epic, settings).descriptor());
        assertEquals(2, descriptors.stream().filter(tool -> context.allowsTool(tool.name())
                && context.hasPermission(tool.permissionCode()) && tool.allowedTriggers().contains(context.trigger())).count());
        assertTrue(context.grantedWriteToolNames().isEmpty());
    }
    @Test void pausedQueriesAreRejectedAtBothToolAndHttpEntrances() {
        settings.save(new GameSettingsService.Settings(false, false, "CN"));
        assertThrows(IllegalStateException.class, () -> GameTools.steam(steam, settings).execute(null, new PluginAiToolCall(GameTools.STEAM, Map.of("game", "1245620"))));
        assertThrows(IllegalStateException.class, () -> GameTools.epic(epic, settings).execute(null, new PluginAiToolCall(GameTools.EPIC, Map.of())));
        var http = new GameHttpFacade(steam, epic, settings, null, null);
        var request = request("{}");
        assertThrows(IllegalStateException.class, () -> http.steam(request));
        assertThrows(IllegalStateException.class, () -> http.epic(request));
    }
    @Test void toolsRejectWrongArgumentTypesBeforeFetching() {
        assertThrows(IllegalArgumentException.class, () -> GameTools.steam(steam, settings).execute(null, new PluginAiToolCall(GameTools.STEAM, Map.of("game", 1245620))));
        assertThrows(IllegalArgumentException.class, () -> GameTools.epic(epic, settings).execute(null, new PluginAiToolCall(GameTools.EPIC, Map.of("includeUpcoming", "false"))));
    }
    @Test void nullSettingsBodyCannotOverwriteExistingConfiguration() {
        settings.save(new GameSettingsService.Settings(false, true, "US"));
        var http = new GameHttpFacade(steam, epic, settings, null, null);
        assertThrows(IllegalArgumentException.class, () -> http.saveSettings(request("null")));
        assertThrows(IllegalArgumentException.class, () -> http.saveGroup(request("null")));
        assertEquals(new GameSettingsService.Settings(false, true, "US"), settings.get());
    }
    private static PluginHttpRequest request(String body) { return new PluginHttpRequest("PUT", "/admin/settings", Map.of(), Map.of(), body, null); }
}

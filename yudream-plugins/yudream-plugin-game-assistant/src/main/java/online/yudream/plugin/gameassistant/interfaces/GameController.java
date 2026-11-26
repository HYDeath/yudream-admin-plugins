package online.yudream.plugin.gameassistant.interfaces;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.*;
import online.yudream.plugin.gameassistant.bootstrap.GameAssistantPlugin;

public final class GameController {
    private final GameHttpFacade http;
    public GameController(GameHttpFacade http) { this.http = http; }
    @PluginHttpEndpoint(method = "GET", path = "/query/steam", permission = GameAssistantPlugin.VIEW)
    public PluginHttpResponse steam(PluginHttpRequest request) { return http.steam(request); }
    @PluginHttpEndpoint(method = "GET", path = "/query/epic", permission = GameAssistantPlugin.VIEW)
    public PluginHttpResponse epic(PluginHttpRequest request) { return http.epic(request); }
    @PluginHttpEndpoint(method = "GET", path = "/query/screenshot", permission = GameAssistantPlugin.VIEW)
    public PluginHttpResponse screenshot(PluginHttpRequest request) { return http.screenshot(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/settings", permission = GameAssistantPlugin.CONFIG)
    public PluginHttpResponse settings(PluginHttpRequest request) { return http.settings(); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/settings", permission = GameAssistantPlugin.CONFIG)
    public PluginHttpResponse saveSettings(PluginHttpRequest request) { return http.saveSettings(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/group-settings", permission = GameAssistantPlugin.CONFIG)
    public PluginHttpResponse group(PluginHttpRequest request) { return http.group(request); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/group-settings", permission = GameAssistantPlugin.CONFIG)
    public PluginHttpResponse saveGroup(PluginHttpRequest request) { return http.saveGroup(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/options/connections", permission = GameAssistantPlugin.CONFIG)
    public PluginHttpResponse connections(PluginHttpRequest request) { return http.connections(); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/options/groups", permission = GameAssistantPlugin.CONFIG)
    public PluginHttpResponse groups(PluginHttpRequest request) { return http.groups(request); }
}

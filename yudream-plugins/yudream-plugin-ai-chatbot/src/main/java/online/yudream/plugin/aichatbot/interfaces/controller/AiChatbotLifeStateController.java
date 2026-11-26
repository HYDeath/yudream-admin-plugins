package online.yudream.plugin.aichatbot.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.aichatbot.bootstrap.AiChatbotPlugin;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotLifeStateHttpFacade;

public final class AiChatbotLifeStateController {
    private final AiChatbotLifeStateHttpFacade http;
    public AiChatbotLifeStateController(AiChatbotLifeStateHttpFacade http) { this.http = http; }
    @PluginHttpEndpoint(method = "GET", path = "/admin/life-state/settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse settings(PluginHttpRequest request) { return http.settings(request); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/life-state/settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse saveSettings(PluginHttpRequest request) { return http.saveSettings(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/life-state/status", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse status(PluginHttpRequest request) { return http.status(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/life-state/day", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse day(PluginHttpRequest request) { return http.day(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/life-state/generate", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse generate(PluginHttpRequest request) { return http.generate(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/life-state/options/connections", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse connections(PluginHttpRequest request) { return http.connections(); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/life-state/options/groups", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse groups(PluginHttpRequest request) { return http.groups(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/life-state/options/providers", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse providers(PluginHttpRequest request) { return http.providers(); }
}

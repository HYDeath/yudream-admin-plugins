package online.yudream.plugin.aichatbot.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.*;
import online.yudream.plugin.aichatbot.bootstrap.AiChatbotPlugin;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotKnowledgeHttpFacade;

public final class AiChatbotKnowledgeController {
    private final AiChatbotKnowledgeHttpFacade http;
    public AiChatbotKnowledgeController(AiChatbotKnowledgeHttpFacade http) { this.http = http; }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse page(PluginHttpRequest request) { return http.page(request); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/knowledge/entry", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse save(PluginHttpRequest request) { return http.save(request); }
    @PluginHttpEndpoint(method = "DELETE", path = "/admin/knowledge/entry", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse delete(PluginHttpRequest request) { return http.delete(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge/group-settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse settings(PluginHttpRequest request) { return http.groupSettings(request); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/knowledge/group-settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse saveSettings(PluginHttpRequest request) { return http.saveGroupSettings(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge/status", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse status(PluginHttpRequest request) { return http.status(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/knowledge/extract", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse extract(PluginHttpRequest request) { return http.extract(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge/trend-settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse trends(PluginHttpRequest request) { return http.trendSettings(); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/knowledge/trend-settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse saveTrends(PluginHttpRequest request) { return http.saveTrendSettings(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/knowledge/collect", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse collect(PluginHttpRequest request) { return http.collect(); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge/sources", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse sources(PluginHttpRequest request) { return http.sources(); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge/options/connections", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse connections(PluginHttpRequest request) { return http.connections(); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge/options/groups", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse groups(PluginHttpRequest request) { return http.groups(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge/options/providers", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse providers(PluginHttpRequest request) { return http.providers(); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge/index-settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse indexSettings(PluginHttpRequest request) { return http.indexSettings(); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/knowledge/index-settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse saveIndexSettings(PluginHttpRequest request) { return http.saveIndexSettings(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/knowledge/index-status", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse indexStatus(PluginHttpRequest request) { return http.indexStatus(); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/knowledge/rebuild-indexes", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse rebuildIndexes(PluginHttpRequest request) { return http.rebuildIndexes(); }
}

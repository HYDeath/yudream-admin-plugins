package online.yudream.plugin.aichatbot.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.aichatbot.bootstrap.AiChatbotPlugin;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotTriggerTraceHttpFacade;

public final class AiChatbotTriggerTraceController {
    private final AiChatbotTriggerTraceHttpFacade http;
    public AiChatbotTriggerTraceController(AiChatbotTriggerTraceHttpFacade http) { this.http = http; }
    @PluginHttpEndpoint(method = "GET", path = "/admin/trigger-traces", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse page(PluginHttpRequest request) { return http.page(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/trigger-trace", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse detail(PluginHttpRequest request) { return http.detail(request); }
}

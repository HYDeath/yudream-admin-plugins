package online.yudream.plugin.aichatbot.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.aichatbot.bootstrap.AiChatbotPlugin;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotMediaHttpFacade;

public final class AiChatbotMediaController {
    private final AiChatbotMediaHttpFacade http;
    public AiChatbotMediaController(AiChatbotMediaHttpFacade http) { this.http = http; }
    @PluginHttpEndpoint(method = "GET", path = "/admin/media-settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse settings(PluginHttpRequest request) { return http.settings(); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/media-settings", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse saveSettings(PluginHttpRequest request) { return http.saveSettings(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/stickers", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse list(PluginHttpRequest request) { return http.list(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/stickers/upload", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse upload(PluginHttpRequest request) { return http.upload(request); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/sticker", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse update(PluginHttpRequest request) { return http.update(request); }
    @PluginHttpEndpoint(method = "DELETE", path = "/admin/sticker", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse delete(PluginHttpRequest request) { return http.delete(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/sticker/content", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse content(PluginHttpRequest request) { return http.content(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/sticker/thumbnail", permission = AiChatbotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse thumbnail(PluginHttpRequest request) { return http.thumbnail(request); }
}

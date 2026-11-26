package online.yudream.plugin.aichatbot.interfaces.http;

import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotMediaSettings;
import online.yudream.plugin.aichatbot.application.service.AiChatbotMediaService;
import online.yudream.plugin.aichatbot.application.service.AiChatbotMediaSettingsService;
import online.yudream.plugin.aichatbot.application.service.AiChatbotStickerService;
import online.yudream.plugin.aichatbot.interfaces.support.JsonSupport;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class AiChatbotMediaHttpFacade {
    private final AiChatbotMediaSettingsService settings;
    private final AiChatbotStickerService stickers;
    private final AiChatbotMediaService media;
    private final FrameworkServices framework;
    public record SettingsRequest(AiChatbotMediaSettings settings) { }
    public record StickerRequest(String id, String name, String description, List<String> tags, boolean enabled) { }

    public AiChatbotMediaHttpFacade(AiChatbotMediaSettingsService settings, AiChatbotStickerService stickers,
            AiChatbotMediaService media, FrameworkServices framework) {
        this.settings = settings; this.stickers = stickers; this.media = media; this.framework = framework;
    }
    public PluginHttpResponse settings() { return PluginHttpResponse.ok(settings.get()); }
    public PluginHttpResponse saveSettings(PluginHttpRequest request) {
        var body = JsonSupport.read(request.body(), SettingsRequest.class);
        return PluginHttpResponse.ok(settings.save(body.settings()));
    }
    public PluginHttpResponse list(PluginHttpRequest request) {
        String source = query(request, "source"), status = query(request, "status");
        if (!source.isBlank() && !List.of("UPLOAD", "COLLECTED").contains(source)) throw new IllegalArgumentException("表情来源无效");
        if (!status.isBlank() && !List.of("enabled", "disabled").contains(status)) throw new IllegalArgumentException("表情状态无效");
        return PluginHttpResponse.ok(stickers.page(query(request, "query"), source, status, integer(request, "page", 1), integer(request, "size", 12)));
    }
    public PluginHttpResponse upload(PluginHttpRequest request) {
        PluginHttpPart file = request.parts() == null ? null : request.parts().get("file");
        if (file == null || !file.isFile()) throw new IllegalArgumentException("请选择图片文件");
        String connection = field(request, "connectionId"), channel = field(request, "channelId");
        if (!connection.isBlank() && framework.messaging().connections().stream().noneMatch(value -> connection.equals(value.id())))
            throw new IllegalArgumentException("机器人连接不存在");
        return PluginHttpResponse.ok(media.upload(file.data(), field(request, "name"), field(request, "description"),
                Arrays.stream(field(request, "tags").split("[,，、]")).map(String::strip).filter(value -> !value.isEmpty()).toList(),
                connection, channel, Boolean.parseBoolean(field(request, "recognize")), Boolean.parseBoolean(field(request, "enabled")),
                request.principal() == null ? null : new online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext(request.principal().userId(), null,
                        null, null, null, "STICKER_UPLOAD", java.util.UUID.randomUUID().toString(), List.of(), List.of())));
    }
    public PluginHttpResponse update(PluginHttpRequest request) {
        var body = JsonSupport.read(request.body(), StickerRequest.class);
        if (body.name() == null || body.name().isBlank()) throw new IllegalArgumentException("表情包名称不能为空");
        return PluginHttpResponse.ok(stickers.update(body.id(), body.name(), body.description(), body.tags(), body.enabled()));
    }
    public PluginHttpResponse delete(PluginHttpRequest request) { stickers.delete(query(request, "id")); return PluginHttpResponse.noContent(); }
    public PluginHttpResponse content(PluginHttpRequest request) {
        var sticker = stickers.get(query(request, "id"));
        return new PluginHttpResponse(200, Map.of("Cache-Control", "private, no-store", "X-Content-Type-Options", "nosniff"),
                sticker.contentType(), stickers.content(sticker.id()), false);
    }
    public PluginHttpResponse thumbnail(PluginHttpRequest request) {
        return new PluginHttpResponse(200, Map.of("Cache-Control", "private, no-store", "X-Content-Type-Options", "nosniff"),
                "image/png", stickers.thumbnail(query(request, "id")), false);
    }
    private String field(PluginHttpRequest request, String key) { var part = request.parts().get(key); return part == null ? "" : part.text().strip(); }
    private String query(PluginHttpRequest request, String key) { var values = request.query().get(key); return values == null || values.isEmpty() ? "" : values.getFirst().strip(); }
    private int integer(PluginHttpRequest request, String key, int fallback) {
        String value = query(request, key); if (value.isBlank()) return fallback;
        try { return Integer.parseInt(value); } catch (NumberFormatException error) { throw new IllegalArgumentException(key + "必须为整数"); }
    }
}

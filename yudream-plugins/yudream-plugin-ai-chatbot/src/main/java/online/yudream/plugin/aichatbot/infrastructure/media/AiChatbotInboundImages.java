package online.yudream.plugin.aichatbot.infrastructure.media;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 只读取当前消息明确的图片附件，不把引用文本中的 URL 或旧消息附件当成本次图片。 */
public final class AiChatbotInboundImages {
    public record Source(String url, String resourceId) { }

    public List<Source> from(PluginEvent event, int limit) {
        return from(event).stream().limit(Math.max(1, limit)).toList();
    }

    /** 采集遍历本条全部图片，回复中的识图条数限制不用于截断采集。 */
    public List<Source> from(PluginEvent event) {
        if (!(event.nativeData() instanceof Map<?, ?> data)) return List.of();
        Map<String, Source> images = new LinkedHashMap<>();
        if (data.get("segments") instanceof List<?> segments) {
            for (Object item : segments) {
                if (!(item instanceof Map<?, ?> segment) || !"image".equals(segment.get("type"))) continue;
                if (segment.get("data") instanceof Map<?, ?> values) {
                    add(images, first(values, "temp_url", "url", "uri"), first(values, "resource_id"));
                }
            }
        }
        if (data.get("attachments") instanceof List<?> attachments) {
            for (Object item : attachments) {
                if (!(item instanceof Map<?, ?> values)) continue;
                String mime = first(values, "content_type", "contentType");
                String filename = first(values, "filename", "name").toLowerCase(java.util.Locale.ROOT);
                if (mime.startsWith("image/") || filename.matches(".*\\.(png|jpe?g|gif|bmp)$"))
                    add(images, first(values, "url", "resource_url"), "");
            }
        }
        return List.copyOf(images.values());
    }

    private void add(Map<String, Source> images, String url, String resource) {
        if (url.isBlank() && resource.isBlank()) return;
        if (!url.isBlank() && !url.contains("://")) url = "https://" + (url.startsWith("//") ? url.substring(2) : url);
        images.putIfAbsent(url.isBlank() ? "resource:" + resource : url, new Source(url, resource));
    }
    private static String first(Map<?, ?> values, String... keys) {
        for (String key : keys) { Object value = values.get(key); if (value instanceof String text && !text.isBlank()) return text.strip(); }
        return "";
    }
}

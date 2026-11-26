package online.yudream.plugin.aichatbot.interfaces.http;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.aichatbot.application.service.AiChatbotTriggerTraceService;

public final class AiChatbotTriggerTraceHttpFacade {
    private final AiChatbotTriggerTraceService traces;
    public AiChatbotTriggerTraceHttpFacade(AiChatbotTriggerTraceService traces) { this.traces = traces; }
    public PluginHttpResponse page(PluginHttpRequest request) {
        return PluginHttpResponse.ok(traces.page(query(request, "connectionId"), query(request, "channelId"),
                query(request, "mode"), query(request, "outcome"), query(request, "query"),
                timestamp(request, "from"), timestamp(request, "to"), integer(request, "page", 1), integer(request, "size", 20)));
    }
    public PluginHttpResponse detail(PluginHttpRequest request) { return PluginHttpResponse.ok(traces.detail(query(request, "id"))); }
    private String query(PluginHttpRequest request, String key) {
        var values = request.query().get(key); return values == null || values.isEmpty() ? "" : values.getFirst().strip();
    }
    private int integer(PluginHttpRequest request, String key, int fallback) {
        String value = query(request, key); if (value.isBlank()) return fallback;
        try { return Integer.parseInt(value); } catch (NumberFormatException error) { throw new IllegalArgumentException(key + "必须为整数"); }
    }
    private Long timestamp(PluginHttpRequest request, String key) {
        String value = query(request, key); if (value.isBlank()) return null;
        try { return Long.parseLong(value); } catch (NumberFormatException error) { throw new IllegalArgumentException(key + "必须为毫秒时间戳"); }
    }
}

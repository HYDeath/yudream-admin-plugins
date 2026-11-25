package online.yudream.base.plugin.polls.interfaces.support;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import online.yudream.base.plugin.polls.application.NotFoundException;
import online.yudream.base.plugin.polls.risk.RiskDecision;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

/** 控制器共享的 HTTP 小工具：查询参数、路径段、IP 提取与异常到状态码的映射。 */
public final class HttpSupport {
    private HttpSupport() {
    }

    public static String first(PluginHttpRequest request, String key) {
        List<String> values = request.query().get(key);
        return values == null || values.isEmpty() ? "" : values.get(0);
    }

    public static int pageParam(PluginHttpRequest request) {
        return intParam(first(request, "page"), 1, 1, 100000);
    }

    public static int sizeParam(PluginHttpRequest request, int fallback) {
        return intParam(first(request, "size"), fallback, 1, 100);
    }

    private static int intParam(String raw, int fallback, int min, int max) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, value));
        }
        catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static List<String> segments(String path) {
        String trimmed = path == null ? "" : path;
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.isEmpty()) {
            return List.of();
        }
        List<String> segments = new ArrayList<>();
        for (String segment : trimmed.split("/")) {
            segments.add(decode(segment));
        }
        return segments;
    }

    /** 锚点段之后的下一段（不存在返回 null）。 */
    public static String segmentAfter(String path, String anchor) {
        List<String> segments = segments(path);
        for (int i = 0; i < segments.size() - 1; i++) {
            if (anchor.equals(segments.get(i))) {
                return segments.get(i + 1);
            }
        }
        return null;
    }

    public static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    /**
     * 取调用方 IP：优先 X-Forwarded-For 第一段（反向代理场景），
     * 其次 X-Real-IP，最后回退到 header 中无可用值时的空串。
     * 插件无法直接读到 socket 地址，因此必须依赖宿主透传的代理头。
     */
    public static String clientIp(PluginHttpRequest request) {
        String forwarded = header(request, "x-forwarded-for");
        if (!forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String real = header(request, "x-real-ip");
        if (!real.isBlank()) {
            return real.trim();
        }
        return "";
    }

    private static String header(PluginHttpRequest request, String name) {
        for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue() == null || entry.getValue().isEmpty() ? "" : entry.getValue().get(0);
            }
        }
        return "";
    }

    /** 风控拒绝映射为 429（带 retryAfterSeconds），便于前端提示等待。 */
    public static PluginHttpResponse riskDenied(RiskDecision decision) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("code", 429);
        body.put("message", decision.message());
        body.put("reason", decision.reason());
        if (decision.retryAfterSeconds() > 0) {
            body.put("retryAfterSeconds", decision.retryAfterSeconds());
        }
        return PluginHttpResponse.rawJson(429, body);
    }

    public static PluginHttpResponse unauthorized() {
        return PluginHttpResponse.rawJson(401, Map.of("code", 401, "message", "请先登录后再操作"));
    }

    /**
     * 统一异常映射：NotFoundException → 404，参数/状态错误 → 400，
     * 其余异常冒泡给宿主全局处理器（500）。响应体与宿主 Result 同样携带 message 字段。
     */
    public static PluginHttpResponse guard(Supplier<PluginHttpResponse> handler) {
        try {
            return handler.get();
        }
        catch (NotFoundException e) {
            return PluginHttpResponse.rawJson(404, Map.of("code", 404, "message", e.getMessage()));
        }
        catch (IllegalArgumentException | IllegalStateException e) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", e.getMessage()));
        }
    }
}

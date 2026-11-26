package online.yudream.base.plugin.mcguild.interfaces.support;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.mcguild.application.service.GuildLogoService;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

/** 控制器共用的边界解析：查询参数、路径参数、主体 ID 与统一错误响应。 */
public final class HttpSupport {

    private HttpSupport() {
    }

    public static String query(PluginHttpRequest request, String key) {
        List<String> values = request.query() == null ? null : request.query().get(key);
        if (values == null || values.isEmpty()) {
            return null;
        }
        String value = values.getFirst();
        return value == null || value.isBlank() ? null : value.trim();
    }

    public static int number(PluginHttpRequest request, String key, int fallback) {
        String raw = query(request, key);
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static int page(PluginHttpRequest request) {
        return Math.max(number(request, "page", 1), 1);
    }

    public static int size(PluginHttpRequest request, int fallback) {
        int value = number(request, "size", fallback);
        return Math.min(Math.max(value, 1), 200);
    }

    /** 取路径第 index 段（0 基，path 已去掉插件前缀）；缺失返回空串。 */
    public static String path(PluginHttpRequest request, int index) {
        String path = request.path() == null ? "" : request.path();
        String[] parts = path.split("/");
        int seen = -1;
        for (String part : parts) {
            if (part == null || part.isEmpty()) {
                continue;
            }
            seen++;
            if (seen == index) {
                return URLDecoder.decode(part, StandardCharsets.UTF_8);
            }
        }
        return "";
    }

    /** 登录态用户 ID（字符串）；匿名返回空串。 */
    public static String userId(PluginHttpRequest request) {
        if (request.principal() == null || request.principal().userId() == null) {
            return "";
        }
        return String.valueOf(request.principal().userId());
    }

    public static boolean hasPermission(PluginHttpRequest request, String permission) {
        return request.principal() != null && request.principal().hasPermission(permission);
    }

    public static PluginHttpResponse badRequest(String message) {
        return PluginHttpResponse.rawJson(400, Map.of("message", message));
    }

    public static PluginHttpResponse notFound(String message) {
        return PluginHttpResponse.rawJson(404, Map.of("message", message));
    }

    public static PluginHttpResponse forbidden(String message) {
        return PluginHttpResponse.rawJson(403, Map.of("message", message));
    }

    public static PluginHttpResponse serverError(String message) {
        return PluginHttpResponse.rawJson(500, Map.of("message", message));
    }

    /** 把业务异常映射成状态码：权限 403 / 不存在 404 / 其余 400，避免把 500 暴露给用户。 */
    public static PluginHttpResponse handle(RuntimeException error) {
        if (error instanceof GuildLogoService.LogoPermissionException) {
            return forbidden(error.getMessage());
        }
        if (error instanceof GuildLogoService.LogoNotFoundException) {
            return notFound(error.getMessage());
        }
        if (error instanceof IllegalStateException) {
            // 同步类失败（数据源不可达等）用 502 语义更贴切，前端按「同步失败」提示。
            return PluginHttpResponse.rawJson(502, Map.of("message", safe(error)));
        }
        return badRequest(safe(error));
    }

    private static String safe(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? "请求处理失败" : message;
    }
}

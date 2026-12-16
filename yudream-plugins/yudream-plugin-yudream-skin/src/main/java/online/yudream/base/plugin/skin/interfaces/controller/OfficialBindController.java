package online.yudream.base.plugin.skin.interfaces.controller;

import online.yudream.base.plugin.skin.application.service.OfficialBindService;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 正版绑定（/me/** 用户面 + /official-bind/callback 公开回调 + /admin 设置）。 */
public class OfficialBindController {

    private final OfficialBindService service;

    public OfficialBindController(OfficialBindService service) {
        this.service = service;
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/official-bind/status",
            permission = "plugin:yudream-skin:user")
    public Object status(PluginHttpRequest request) {
        return service.status(ownerId(request));
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/official-bind/start",
            permission = "plugin:yudream-skin:user")
    public Object start(PluginHttpRequest request) {
        return service.start(ownerId(request), System.currentTimeMillis());
    }

    /**
     * 正版会话直通：仅供已认证的原生启动器拿到本人的短期 Minecraft Java token；
     * 不走宿主 Result 信封，且禁止中间缓存。启动器应存入操作系统安全存储并按 expiresAt 续签。
     */
    @PluginHttpEndpoint(method = "POST", path = "/me/official-bind/session",
            permission = "plugin:yudream-skin:user", wrapResult = false)
    public PluginHttpResponse mintSession(PluginHttpRequest request) {
        try {
            Map<String, Object> body = service.mintOfficialSession(ownerId(request));
            return new PluginHttpResponse(200, Map.of(
                    "Cache-Control", "no-store, max-age=0",
                    "Pragma", "no-cache"
            ), "application/json", body, false);
        } catch (IllegalArgumentException e) {
            return PluginHttpResponse.rawJson(400, Map.of("error", "official-session-failed", "errorMessage", online.yudream.base.plugin.skin.infrastructure.official.ErrorText.message(e)));
        }
    }

    @PluginHttpEndpoint(method = "DELETE", path = "/me/official-bind",
            permission = "plugin:yudream-skin:user")
    public Object unbind(PluginHttpRequest request) {
        service.unbind(ownerId(request));
        return Map.of("unbound", true);
    }

    @PluginHttpEndpoint(method = "GET", path = "/official-bind/callback", wrapResult = false)
    public PluginHttpResponse callback(PluginHttpRequest request) {
        String code = firstQuery(request, "code");
        String state = firstQuery(request, "state");
        String error = firstQuery(request, "error");
        try {
            if (error != null && !error.isBlank()) {
                return callbackPage(false, "官方授权被取消或失败，请重试");
            }
            if (code == null || code.isBlank()) {
                return callbackPage(false, "授权回调缺少 code 参数");
            }
            service.callback(state, code, System.currentTimeMillis());
            return callbackPage(true, "正版角色已绑定，可以关闭此窗口。");
        } catch (IllegalArgumentException e) {
            return callbackPage(false, online.yudream.base.plugin.skin.infrastructure.official.ErrorText.message(e));
        } catch (IllegalStateException e) {
            return callbackPage(false, online.yudream.base.plugin.skin.infrastructure.official.ErrorText.message(e));
        }
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/official-bind/settings",
            permission = "plugin:yudream-skin:manage")
    public Object settings() {
        return service.settings();
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/official-bind/settings",
            permission = "plugin:yudream-skin:manage")
    public Object saveSettings(PluginHttpRequest request) {
        Map<String, Object> body = readMap(request.body());
        Object loginEnabled = body.get("loginEnabled");
        return service.saveSettings(Boolean.TRUE.equals(body.get("enabled")),
                body.get("clientId") == null ? null : String.valueOf(body.get("clientId")),
                body.get("clientSecret") == null ? null : String.valueOf(body.get("clientSecret")),
                loginEnabled == null ? null : Boolean.TRUE.equals(loginEnabled));
    }

    /**
     * 微软账号登录回跳落点（公开端点，需在 Azure 登记）：跑完官方链路后把浏览器转交站点回调页；
     * 失败（含未绑定正版）直接展示中文原因，不交给宿主（宿主会把插件异常统一显示为系统内部错误）。
     */
    @PluginHttpEndpoint(method = "GET", path = "/official-login/callback", wrapResult = false)
    public PluginHttpResponse loginCallback(PluginHttpRequest request) {
        String error = firstQuery(request, "error");
        if (error != null && !error.isBlank()) {
            return loginErrorPage(400, "微软授权已取消或失败，请回到登录页重试。");
        }
        try {
            var landing = service.loginCallback(firstQuery(request, "state"), firstQuery(request, "code"),
                    System.currentTimeMillis());
            return new PluginHttpResponse(302, Map.of(
                    "Location", landing.redirectUrl(),
                    "Cache-Control", "no-store, max-age=0",
                    "Referrer-Policy", "no-referrer"
            ), "text/html;charset=UTF-8", "", false);
        } catch (IllegalArgumentException e) {
            return loginErrorPage(400, online.yudream.base.plugin.skin.infrastructure.official.ErrorText.message(e));
        } catch (RuntimeException e) {
            return loginErrorPage(502, "微软登录暂时无法完成，请稍后重试。");
        }
    }

    private PluginHttpResponse loginErrorPage(int status, String message) {
        String text = html(message == null || message.isBlank() ? "微软登录失败" : message);
        String page = "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>微软账号登录</title></head><body style=\"font-family:system-ui,sans-serif;margin:0;"
                + "min-height:100vh;display:flex;align-items:center;justify-content:center;background:#f8fafc;color:#0f172a\">"
                + "<main style=\"max-width:30rem;padding:2rem;text-align:center\">"
                + "<h1 style=\"font-size:1.25rem;margin:0 0 1rem\">微软账号登录未完成</h1>"
                + "<p style=\"margin:0 0 1.25rem;line-height:1.7\">" + text + "</p>"
                + "<p style=\"margin:0;color:#475569;font-size:.875rem\">从启动器发起的登录请回到启动器重新操作。</p>"
                + "<p style=\"margin:1.25rem 0 0\"><a href=\"/login\">返回登录页</a></p>"
                + "</main></body></html>";
        return new PluginHttpResponse(status, Map.of(
                "Cache-Control", "no-store, max-age=0",
                "X-Content-Type-Options", "nosniff"
        ), "text/html;charset=UTF-8", page, false);
    }

    private PluginHttpResponse callbackPage(boolean success, String message) {
        String safeMessage = html(message == null ? "授权失败" : message);
        String payload = online.yudream.base.plugin.skin.infrastructure.support.JsonSupport.write(Map.of(
                "type", "yudream-official-bind",
                "success", success,
                "message", message == null ? "授权失败" : message
        )).replace("<", "\\u003c").replace(">", "\\u003e").replace("&", "\\u0026");
        String html = "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\">"
                + "<title>正版角色绑定</title><body><p>" + safeMessage + "</p>"
                + "<script>if(window.opener){window.opener.postMessage(" + payload
                + ",window.location.origin)}setTimeout(function(){window.close()},300)</script></body></html>";
        return new PluginHttpResponse(success ? 200 : 400, Map.of(
                "Cache-Control", "no-store, max-age=0",
                "X-Content-Type-Options", "nosniff"
        ), "text/html;charset=UTF-8", html, false);
    }

    private String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private String ownerId(PluginHttpRequest request) {
        if (request.principal() == null || request.principal().userId() == null) {
            throw new IllegalStateException("需要站点登录会话");
        }
        return String.valueOf(request.principal().userId());
    }

    private String firstQuery(PluginHttpRequest request, String key) {
        List<String> values = request.query().get(key);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String body) {
        return online.yudream.base.plugin.skin.infrastructure.support.JsonSupport.readMap(body);
    }
}

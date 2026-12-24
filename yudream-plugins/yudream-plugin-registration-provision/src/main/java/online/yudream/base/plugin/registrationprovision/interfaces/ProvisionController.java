package online.yudream.base.plugin.registrationprovision.interfaces;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.registrationprovision.application.ProvisionService;
import online.yudream.base.plugin.registrationprovision.bootstrap.RegistrationProvisionPlugin;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;

import java.util.Map;

public final class ProvisionController {
    private final ProvisionService service;
    private final ObjectMapper mapper = new ObjectMapper();
    private final online.yudream.base.plugin.registrationprovision.application.ProvisionSettings settings;
    public ProvisionController(ProvisionService service, online.yudream.base.plugin.registrationprovision.application.ProvisionSettings settings) { this.service = service; this.settings = settings; }

    @PluginHttpEndpoint(method = "GET", path = "/admin/settings/schema", permission = RegistrationProvisionPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse schema() { return PluginHttpResponse.ok(settings.schema()); }

    @PluginHttpEndpoint(method = "GET", path = "/admin/settings", permission = RegistrationProvisionPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse adminSettings() { return PluginHttpResponse.ok(settings.effective()); }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/settings", permission = RegistrationProvisionPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse saveSettings(PluginHttpRequest request) {
        try { return PluginHttpResponse.ok(settings.update(mapper.readValue(request.body(), new TypeReference<>() {}))); }
        catch (Exception e) { return PluginHttpResponse.rawJson(400, Map.of("code",400,"message", safeMessage(e))); }
    }

    /** 共享登录库写权限自检：缺权限时正版绑定 / 正版改名同步会整体失败，这里直接给出缺项与补授语句。 */
    @PluginHttpEndpoint(method = "GET", path = "/admin/db-privileges", permission = RegistrationProvisionPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse dbPrivileges() {
        try {
            return PluginHttpResponse.ok(new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles().privilegeReport());
        } catch (IllegalStateException error) {
            return PluginHttpResponse.rawJson(503, Map.of("code", 503, "message", safeMessage(error)));
        }
    }

    /** 超过两个游戏 ID 的老账号清单（只读）。 */
    @PluginHttpEndpoint(method = "GET", path = "/admin/over-limit", permission = RegistrationProvisionPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse overLimit() {
        try {
            return PluginHttpResponse.ok(Map.of("limit", 2, "accounts", service.overLimit()));
        } catch (IllegalStateException error) {
            return PluginHttpResponse.rawJson(503, Map.of("code", 503, "message", safeMessage(error)));
        }
    }

    /** 正版改名没能完成的角色（新名被别人占用），供管理员处理。 */
    @PluginHttpEndpoint(method = "GET", path = "/admin/rename-notices", permission = RegistrationProvisionPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse renameNotices() {
        return PluginHttpResponse.ok(Map.of("records", service.renameNotices()));
    }

    static final String NOT_LOGGED_IN = "未登录或登录已过期";

    /**
     * 公开：游戏 ID 是否可注册（不区分大小写）+ 正版状态。带有效会话时本人已占用的名称视为可用；
     * 会话过期时宿主按匿名处理（不报 401），所以本人名称会显示为已占用——已登录页面应改用 /me/name-check。
     */
    @PluginHttpEndpoint(method = "GET", path = "/public/name-check")
    public PluginHttpResponse nameCheck(PluginHttpRequest request) {
        return nameCheck(request, request.principal());
    }

    /**
     * 登录版：与 /public/name-check 响应相同，查询者固定为当前登录用户（QQ 注册时官网用户名即游戏 ID，
     * 本人占用不算冲突）。会话失效返回 401，前端据此提示重新登录，而不是误报「已被绑定」。
     */
    @PluginHttpEndpoint(method = "GET", path = "/me/name-check")
    public PluginHttpResponse myNameCheck(PluginHttpRequest request) {
        PluginPrincipal principal = request.principal();
        if (principal == null || principal.userId() == null) {
            return PluginHttpResponse.rawJson(401, Map.of("code", 401, "message", NOT_LOGGED_IN));
        }
        return nameCheck(request, principal);
    }

    private PluginHttpResponse nameCheck(PluginHttpRequest request, PluginPrincipal principal) {
        try {
            String me = principal == null || principal.userId() == null ? "" : String.valueOf(principal.userId());
            var values = request.query() == null ? null : request.query().get("name");
            String raw = values == null || values.isEmpty() ? "" : String.valueOf(values.getFirst());
            return PluginHttpResponse.ok(service.nameCheck(raw, me));
        } catch (IllegalStateException error) {
            return PluginHttpResponse.rawJson(503, Map.of("code", 503, "message", safeMessage(error)));
        }
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/status", permission = RegistrationProvisionPlugin.USE_PERMISSION)
    public PluginHttpResponse status(PluginHttpRequest request) {
        return PluginHttpResponse.ok(service.status(userId(request)));
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/provision/{userId}", permission = RegistrationProvisionPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse provision(PluginHttpRequest request) {
        try {
            Map<String,Object> body = mapper.readValue(request.body(), new TypeReference<>() {});
            String playerName = body.get("playerName") == null ? "" : String.valueOf(body.get("playerName"));
            return PluginHttpResponse.ok(service.provision(lastSegment(request.path()), playerName));
        } catch (RuntimeException | java.io.IOException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code",400,"message", safeMessage(error)));
        }
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/primary", permission = RegistrationProvisionPlugin.USE_PERMISSION)
    public PluginHttpResponse completePrimary(PluginHttpRequest request) {
        try {
            var body = mapper.readTree(request.body());
            return PluginHttpResponse.ok(service.completePrimary(userId(request), body.path("playerName").asText(""),
                    body.path("gamePassword").asText(""), body.path("premiumUuid").asText("")));
        } catch (IllegalArgumentException | IllegalStateException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", safeMessage(error)));
        } catch (java.io.IOException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", "提交内容格式错误"));
        }
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/alt", permission = RegistrationProvisionPlugin.USE_PERMISSION)
    public PluginHttpResponse completeAlt(PluginHttpRequest request) {
        try {
            var body = mapper.readTree(request.body());
            service.ensureAlt(userId(request), body.path("playerName").asText(""), body.path("gamePassword").asText(""));
            return PluginHttpResponse.ok(Map.of("gameLoginReady", true));
        } catch (IllegalArgumentException | IllegalStateException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", safeMessage(error)));
        } catch (java.io.IOException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", "提交内容格式错误"));
        }
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/game-roles", permission = RegistrationProvisionPlugin.USE_PERMISSION)
    public PluginHttpResponse gameRoles(PluginHttpRequest request) {
        try { return PluginHttpResponse.ok(service.gameRoles(userId(request))); }
        catch (IllegalStateException error) {
            return PluginHttpResponse.rawJson(503, Map.of("code", 503, "message", safeMessage(error)));
        }
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/premium/revert", permission = RegistrationProvisionPlugin.USE_PERMISSION)
    public PluginHttpResponse revertPremium(PluginHttpRequest request) {
        try {
            var body = mapper.readTree(request.body());
            if (body == null || !body.isObject()) throw new IllegalArgumentException("提交内容格式错误");
            return PluginHttpResponse.ok(service.revertPremium(userId(request), body.path("playerName").asText(""), body.path("confirmName").asText("")));
        } catch (IllegalArgumentException | IllegalStateException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", safeMessage(error)));
        } catch (java.io.IOException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", "提交内容格式错误"));
        }
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/game-credentials", permission = RegistrationProvisionPlugin.USE_PERMISSION)
    public PluginHttpResponse changeGamePassword(PluginHttpRequest request) {
        try {
            var body = mapper.readTree(request.body());
            if (body == null || !body.isObject()) throw new IllegalArgumentException("提交内容格式错误");
            service.changeGamePassword(userId(request), body.path("playerName").asText(""),
                    body.path("currentPassword").asText(""), body.path("newPassword").asText(""));
            return PluginHttpResponse.ok(Map.of("changed", true));
        } catch (IllegalArgumentException | IllegalStateException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", safeMessage(error)));
        } catch (java.io.IOException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", "提交内容格式错误"));
        }
    }

    private static String userId(PluginHttpRequest request) {
        PluginPrincipal principal = request.principal();
        if (principal == null || principal.userId() == null) throw new IllegalStateException("请先登录");
        return String.valueOf(principal.userId());
    }
    /** 异常没有 message 时给出可读兜底，避免 Map.of(null) 二次抛出 NPE 或出现「…失败：null」。 */
    static String safeMessage(Throwable error) {
        if (error == null) return "未知错误";
        String message = error.getMessage();
        if (message != null && !message.isBlank()) return message;
        for (Throwable cause = error.getCause(); cause != null && cause != error; cause = cause.getCause()) {
            if (cause instanceof java.net.http.HttpTimeoutException || cause instanceof java.net.SocketTimeoutException) {
                return "连接 Mojang 超时，请稍后重试";
            }
            if (cause.getMessage() != null && !cause.getMessage().isBlank()) return cause.getMessage();
        }
        return "操作失败（" + error.getClass().getSimpleName() + "）";
    }

    private static String lastSegment(String path) {
        String[] parts = path == null ? new String[0] : path.split("/");
        if (parts.length == 0) throw new IllegalArgumentException("缺少 userId");
        return java.net.URLDecoder.decode(parts[parts.length - 1], java.nio.charset.StandardCharsets.UTF_8);
    }
}

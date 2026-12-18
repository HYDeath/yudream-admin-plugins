package online.yudream.base.plugin.invitation.interfaces;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.invitation.application.InvitationException;
import online.yudream.base.plugin.invitation.application.InvitationService;
import online.yudream.base.plugin.invitation.bootstrap.InvitationPlugin;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

public final class InvitationController {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final InvitationService service;

    public InvitationController(InvitationService service) {
        this.service = service;
    }

    /** 我的邀请码、我的邀请人与已邀请名单（page 从 1 开始）。 */
    @PluginHttpEndpoint(method = "GET", path = "/me/invitation", permission = InvitationPlugin.USE_PERMISSION)
    public PluginHttpResponse mine(PluginHttpRequest request) {
        return guard(() -> service.mine(user(request), page(request)));
    }

    @PluginHttpEndpoint(method = "PUT", path = "/me/code", permission = InvitationPlugin.USE_PERMISSION)
    public PluginHttpResponse changeCode(PluginHttpRequest request) {
        return guard(() -> {
            service.changeCode(user(request), body(request).path("code").asText(""), address(request));
            return service.mine(user(request), 1);
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/code-lookup", permission = InvitationPlugin.USE_PERMISSION)
    public PluginHttpResponse lookup(PluginHttpRequest request) {
        return guard(() -> service.lookup(user(request), query(request, "code"), address(request)));
    }

    /** 被邀请人填写邀请码，绑定后不可更改。 */
    @PluginHttpEndpoint(method = "POST", path = "/me/inviter", permission = InvitationPlugin.USE_PERMISSION)
    public PluginHttpResponse bindInviter(PluginHttpRequest request) {
        return guard(() -> service.bindByCode(user(request), body(request).path("code").asText(""), address(request)));
    }

    /** 旧入口（邀请人按 UID 认领好友）已关闭，保留路径只为给旧页面明确提示。 */
    @PluginHttpEndpoint(method = "POST", path = "/me/bind", permission = InvitationPlugin.USE_PERMISSION)
    public PluginHttpResponse closedClaim(PluginHttpRequest request) {
        return error(410, "不再支持按 UID 绑定好友，请刷新页面，把你的邀请码发给好友填写");
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/summary", permission = InvitationPlugin.USE_PERMISSION)
    public PluginHttpResponse summary(PluginHttpRequest request) {
        return guard(() -> service.summary(user(request)));
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/relations", permission = InvitationPlugin.USE_PERMISSION)
    public PluginHttpResponse relations(PluginHttpRequest request) {
        return guard(() -> Map.of("records", service.relations(user(request))));
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/duplicates", permission = InvitationPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse duplicates(PluginHttpRequest request) {
        return guard(service::duplicates);
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/report-playtime/{userId}", permission = InvitationPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse report(PluginHttpRequest request) {
        return guard(() -> {
            JsonNode playMs = body(request).path("playMs");
            if (!playMs.asText("").matches("[0-9]{1,18}")) throw new InvitationException(400, "playMs 无效");
            service.reportPlaytime(request.path().substring(request.path().lastIndexOf('/') + 1), playMs.asLong());
            return Map.of("accepted", true);
        });
    }

    private static PluginHttpResponse guard(Supplier<Map<String, Object>> action) {
        try {
            return PluginHttpResponse.ok(action.get());
        } catch (InvitationException error) {
            return error(error.status(), error.getMessage());
        } catch (RuntimeException error) {
            System.getLogger("invitation").log(System.Logger.Level.ERROR, "邀请接口处理失败", error);
            return error(500, "操作失败，请稍后重试");
        }
    }

    private static PluginHttpResponse error(int status, String message) {
        return PluginHttpResponse.rawJson(status, Map.of("code", status, "message", message));
    }

    private static String user(PluginHttpRequest request) {
        if (request.principal() == null || request.principal().userId() == null)
            throw new InvitationException(401, "请先登录");
        return String.valueOf(request.principal().userId());
    }

    private static JsonNode body(PluginHttpRequest request) {
        try {
            return JSON.readTree(request.body() == null || request.body().isBlank() ? "{}" : request.body());
        } catch (JsonProcessingException error) {
            throw new InvitationException(400, "请求内容格式不正确");
        }
    }

    private static int page(PluginHttpRequest request) {
        String value = query(request, "page");
        return value.matches("[1-9][0-9]{0,5}") ? Integer.parseInt(value) : 1;
    }

    private static String query(PluginHttpRequest request, String name) {
        List<String> values = request.query() == null ? null : request.query().get(name);
        return values == null || values.isEmpty() || values.getFirst() == null ? "" : values.getFirst();
    }

    /** nginx 用 $remote_addr 覆盖写入 X-Real-IP；取不到时只按账号限流。 */
    private static String address(PluginHttpRequest request) {
        if (request.headers() == null) return "";
        return request.headers().entrySet().stream()
                .filter(entry -> "X-Real-IP".equalsIgnoreCase(entry.getKey()) && entry.getValue() != null && !entry.getValue().isEmpty())
                .map(entry -> String.valueOf(entry.getValue().getFirst()).trim()).findFirst().orElse("");
    }
}

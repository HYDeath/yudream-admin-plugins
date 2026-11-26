package online.yudream.base.plugin.mcguild.interfaces.controller;

import java.util.LinkedHashMap;
import java.util.Map;
import online.yudream.base.plugin.mcguild.application.service.GuildBindingService;
import online.yudream.base.plugin.mcguild.application.service.GuildLogoService;
import online.yudream.base.plugin.mcguild.application.service.GuildQueryService;
import online.yudream.base.plugin.mcguild.bootstrap.McGuildPlugin;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildBinding;
import online.yudream.base.plugin.mcguild.interfaces.support.HttpSupport;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

/**
 * 玩家自助面（/me/**）。
 *
 * <p>身份只从 {@code request.principal().userId()} 推导，请求里出现的任何 userId 一律忽略；
 * MC UUID 只取已审核绑定，不接受请求体传入的 UUID —— 这是「以 UUID 为锚、只允许本公会成员改」
 * 的落地方式。</p>
 */
public class GuildUserController {

    private final GuildQueryService query;
    private final GuildBindingService bindings;
    private final GuildLogoService logos;

    public GuildUserController(GuildQueryService query, GuildBindingService bindings, GuildLogoService logos) {
        this.query = query;
        this.bindings = bindings;
        this.logos = logos;
    }

    /** 我的绑定状态与所属公会。 */
    @PluginHttpEndpoint(method = "GET", path = "/me/profile", permission = McGuildPlugin.VIEW_PERMISSION)
    public PluginHttpResponse profile(PluginHttpRequest request) {
        String userId = HttpSupport.userId(request);
        if (userId.isEmpty()) {
            return HttpSupport.forbidden("请先登录");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        GuildBinding binding = bindings.find(userId).orElse(null);
        body.put("binding", binding == null ? null : bindingView(binding));
        body.put("viewerUuid", binding != null && binding.approvedBinding() ? binding.playerUuid() : "");
        body.put("guilds", query.myGuilds(userId));
        return PluginHttpResponse.ok(body);
    }

    /** 提交/更新 UUID 绑定（需要管理员审核时返回待审核状态）。 */
    @PluginHttpEndpoint(method = "POST", path = "/me/binding", permission = McGuildPlugin.VIEW_PERMISSION)
    public PluginHttpResponse submitBinding(PluginHttpRequest request) {
        String userId = HttpSupport.userId(request);
        if (userId.isEmpty()) {
            return HttpSupport.forbidden("请先登录");
        }
        try {
            Map<String, Object> body = Json.read(request.body());
            GuildBinding binding = bindings.submit(userId, Json.text(body, "playerUuid"),
                    Json.text(body, "playerName"));
            return PluginHttpResponse.ok(bindingView(binding));
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    /** 我的公会详情（含 viewerRole / canEditLogo）。 */
    @PluginHttpEndpoint(method = "GET", path = "/me/guilds/{guildId}", permission = McGuildPlugin.VIEW_PERMISSION)
    public PluginHttpResponse myGuild(PluginHttpRequest request) {
        String userId = HttpSupport.userId(request);
        String guildId = HttpSupport.path(request, 2);
        String uuid = bindings.approvedUuid(userId);
        var detail = query.detail(guildId, uuid);
        if (detail == null) {
            return HttpSupport.notFound("公会不存在或已被同步删除");
        }
        return PluginHttpResponse.ok(detail);
    }

    /**
     * 上传本公会 LOGO（multipart，字段名 file）。
     *
     * <p>表单里可选 {@code guildId} 字段；缺省时用绑定 UUID 所属的第一个公会，
     * 避免前端必须先知道 id 才能上传。</p>
     */
    @PluginHttpEndpoint(method = "POST", path = "/me/logo", permission = McGuildPlugin.VIEW_PERMISSION)
    public PluginHttpResponse uploadLogo(PluginHttpRequest request) {
        String userId = HttpSupport.userId(request);
        if (userId.isEmpty()) {
            return HttpSupport.forbidden("请先登录");
        }
        PluginHttpPart file = findFile(request);
        if (file == null) {
            return HttpSupport.badRequest("请选择要上传的图片（字段名 file）");
        }
        String guildId = partText(request, "guildId");
        if (guildId == null || guildId.isBlank()) {
            var myGuilds = query.myGuilds(userId);
            if (myGuilds.isEmpty()) {
                return HttpSupport.forbidden("你还没有绑定已审核的 Minecraft UUID，或不属于任何公会");
            }
            guildId = myGuilds.getFirst().id();
        }
        try {
            GuildLogoService.LogoResult result = logos.uploadForMe(userId, guildId, file.data(), file.contentType());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("guildId", guildId);
            body.put("width", result.width());
            body.put("height", result.height());
            body.put("bytes", result.bytes());
            body.put("updatedAt", result.updatedAt());
            body.put("logoUrl", "guilds/" + guildId + "/logo");
            return PluginHttpResponse.ok(body);
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    private Map<String, Object> bindingView(GuildBinding binding) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("playerUuid", binding.playerUuid());
        row.put("playerName", binding.playerName());
        row.put("status", binding.status());
        row.put("statusLabel", binding.statusLabel());
        row.put("guildId", binding.guildId());
        row.put("requestedAt", binding.requestedAt());
        row.put("reviewedAt", binding.reviewedAt());
        return row;
    }

    private PluginHttpPart findFile(PluginHttpRequest request) {
        if (request.parts() == null || request.parts().isEmpty()) {
            return null;
        }
        for (PluginHttpPart part : request.parts().values()) {
            if (part != null && part.isFile()) {
                return part;
            }
        }
        return null;
    }

    private String partText(PluginHttpRequest request, String name) {
        if (request.parts() == null) {
            return null;
        }
        PluginHttpPart part = request.parts().get(name);
        return part == null ? null : part.text();
    }

    /** 极简 JSON 读取：只取顶层字符串字段，避免把 Jackson 依赖扩散到控制器。 */
    static final class Json {
        private Json() {
        }

        @SuppressWarnings("unchecked")
        static Map<String, Object> read(String body) {
            if (body == null || body.isBlank()) {
                return Map.of();
            }
            try {
                return MAPPER.readValue(body, Map.class);
            } catch (Exception e) {
                throw new IllegalArgumentException("请求内容不是合法 JSON");
            }
        }

        static String text(Map<String, Object> body, String key) {
            Object value = body.get(key);
            return value == null ? "" : String.valueOf(value).trim();
        }

        private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
                new com.fasterxml.jackson.databind.ObjectMapper();
    }
}

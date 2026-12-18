package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.ymcl.application.service.YmclGameSessionService;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 启动器游戏会话（YGLogin 免密进服）：
 * <ul>
 * <li>{@code POST /v1/game-sessions}：游戏进程拉起后登记，body {@code {profileUuid, profileName, ...}}</li>
 * <li>{@code POST /v1/game-sessions/{id}/heartbeat}：进程存活期间每 60s 续期</li>
 * <li>{@code DELETE /v1/game-sessions/{id}}：进程退出立即结束</li>
 * <li>{@code POST /v1/bridge/game-sessions/active}：YGLogin 进服前查询（X-Ymcl-Bridge-Token）</li>
 * <li>{@code POST /v1/admin/bridge/game-sessions/token}：轮换 YGLogin 查询令牌（仅此时返回明文）</li>
 * </ul>
 * 启动器端点不挂插件 view 权限（普通玩家账号没有它），只要求域会话本人。
 */
public class YmclGameSessionController {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PREFIX = "/v1/game-sessions/";

    private final PluginContext context;
    private final YmclGameSessionService sessions;

    public YmclGameSessionController(PluginContext context, YmclGameSessionService sessions) {
        this.context = context;
        this.sessions = sessions;
    }

    @PluginHttpEndpoint(method = "POST", path = "/v1/game-sessions")
    public PluginHttpResponse register(PluginHttpRequest request) {
        Long userId = userId(request);
        if (userId == null) {
            return error(401, "unauthenticated", "game sessions require a domain session");
        }
        Map<String, Object> body = body(request);
        String profileUuid = YmclGameSessionService.canonicalUuid(body == null ? null : text(body.get("profileUuid")));
        if (profileUuid == null) {
            return error(400, "invalid_body", "profileUuid must be the selected Minecraft profile UUID");
        }
        switch (YmclGameSessionIdentity.owns(context, userId, profileUuid)) {
            case UNAVAILABLE -> {
                return error(503, "skin_unavailable", "profile service is unavailable");
            }
            case NOT_OWNED -> {
                return error(403, "profile_not_owned", "this profile does not belong to the current account");
            }
            case OWNED -> {
            }
        }
        var refusal = YmclGameSessionIdentity.entryRefusal(context, profileUuid);
        if (refusal.isPresent()) {
            return error(403, "entry_denied", refusal.get());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", sessions.register(userId, profileUuid));
        // int：宿主把 long 序列化成字符串，契约要求数字
        result.put("heartbeatSeconds", (int) YmclGameSessionService.HEARTBEAT_SECONDS);
        result.put("ttlSeconds", (int) YmclGameSessionService.TTL_SECONDS);
        return PluginHttpResponse.rawJson(200, result);
    }

    @PluginHttpEndpoint(method = "POST", path = "/v1/game-sessions/{sessionId}/heartbeat")
    public PluginHttpResponse heartbeat(PluginHttpRequest request) {
        Long userId = userId(request);
        if (userId == null) {
            return error(401, "unauthenticated", "game sessions require a domain session");
        }
        if (!sessions.heartbeat(userId, sessionId(request))) {
            return error(404, "unknown_session", "session expired or unknown; register again");
        }
        return PluginHttpResponse.rawJson(200, Map.of("ok", true, "ttlSeconds", (int) YmclGameSessionService.TTL_SECONDS));
    }

    @PluginHttpEndpoint(method = "DELETE", path = "/v1/game-sessions/{sessionId}")
    public PluginHttpResponse end(PluginHttpRequest request) {
        Long userId = userId(request);
        if (userId == null) {
            return error(401, "unauthenticated", "game sessions require a domain session");
        }
        sessions.end(userId, sessionId(request));
        return new PluginHttpResponse(204, Map.of(), "application/json", null, false);
    }

    /** YGLogin：此刻该角色是否有存活的启动器游戏会话（且角色未被停用 / 拒绝）。 */
    @PluginHttpEndpoint(method = "POST", path = "/v1/bridge/game-sessions/active")
    public PluginHttpResponse active(PluginHttpRequest request) {
        if (!sessions.bridgeTokenValid(header(request, "X-Ymcl-Bridge-Token"))) {
            return error(401, "invalid_token", "bridge token is invalid");
        }
        Map<String, Object> body = body(request);
        String profileUuid = YmclGameSessionService.canonicalUuid(body == null ? null : text(body.get("profileUuid")));
        String player = body == null ? null : text(body.get("player"));
        if (profileUuid == null || player == null) {
            return error(400, "invalid_body", "player and profileUuid are required");
        }
        boolean active = sessions.active(profileUuid);
        if (active && YmclGameSessionIdentity.denied(context, player, profileUuid)) {
            return PluginHttpResponse.rawJson(200, Map.of("active", false, "reason", "denied"));
        }
        return PluginHttpResponse.rawJson(200, Map.of("active", active));
    }

    @PluginHttpEndpoint(method = "POST", path = "/v1/admin/bridge/game-sessions/token",
            permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public PluginHttpResponse rotateToken(PluginHttpRequest request) {
        return PluginHttpResponse.json(200, Map.of("token", sessions.rotateBridgeToken()));
    }

    private static Long userId(PluginHttpRequest request) {
        return request.principal() == null ? null : request.principal().userId();
    }

    private static String sessionId(PluginHttpRequest request) {
        String path = request.path() == null ? "" : request.path();
        if (!path.startsWith(PREFIX)) {
            return null;
        }
        String rest = path.substring(PREFIX.length());
        int slash = rest.indexOf('/');
        String id = slash < 0 ? rest : rest.substring(0, slash);
        return id.isBlank() || id.length() > 64 ? null : id;
    }

    private static Map<String, Object> body(PluginHttpRequest request) {
        if (request.body() == null || request.body().isBlank()) {
            return null;
        }
        try {
            return MAPPER.readValue(request.body(), new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception error) {
            return null;
        }
    }

    private static String header(PluginHttpRequest request, String name) {
        if (request.headers() == null) {
            return null;
        }
        for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)
                    && entry.getValue() != null && !entry.getValue().isEmpty()) {
                return entry.getValue().get(0);
            }
        }
        return null;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).strip();
        return text.isEmpty() ? null : text;
    }

    private static PluginHttpResponse error(int status, String code, String message) {
        return PluginHttpResponse.rawJson(status, Map.of("error", code, "message", message));
    }
}

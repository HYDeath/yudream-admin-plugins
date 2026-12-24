package online.yudream.base.plugin.rewarddelivery.interfaces;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.rewarddelivery.application.BridgeAccess;
import online.yudream.base.plugin.rewarddelivery.application.GameKits;
import online.yudream.base.plugin.rewarddelivery.application.GameRewardService;
import online.yudream.base.plugin.rewarddelivery.bootstrap.RewardDeliveryPlugin;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** /bridge 只给游戏服（令牌），/me 只看本人，/admin 需要管理权限。 */
public final class GameRewardController {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final GameRewardService service;
    private final GameKits kits;
    private final BridgeAccess access;

    public GameRewardController(GameRewardService service, GameKits kits, BridgeAccess access) { this.service = service; this.kits = kits; this.access = access; }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/sync", wrapResult = false)
    public PluginHttpResponse sync(PluginHttpRequest request) { return bridge(request, body -> service.sync(text(body, "uuid"), text(body, "instance"), text(body, "server"))); }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/report", wrapResult = false)
    public PluginHttpResponse report(PluginHttpRequest request) {
        return bridge(request, body -> service.report(text(body, "id"), text(body, "claim"), text(body, "instance"),
                body.get("done") instanceof List<?> done ? done.stream().map(String::valueOf).toList() : List.of(), text(body, "status"), text(body, "note")));
    }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/ready", wrapResult = false)
    public PluginHttpResponse ready(PluginHttpRequest request) { return bridge(request, body -> Map.of("players", service.ready())); }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/playtime", wrapResult = false)
    public PluginHttpResponse playtime(PluginHttpRequest request) {
        return bridge(request, body -> service.playtime(text(body, "instance"), body.get("players") instanceof Map<?, ?> players ? players : Map.of()));
    }
    @PluginHttpEndpoint(method = "POST", path = "/bridge/invite", wrapResult = false)
    public PluginHttpResponse invite(PluginHttpRequest request) { return bridge(request, body -> service.invitePanel(text(body, "uuid"))); }
    @PluginHttpEndpoint(method = "POST", path = "/bridge/polls", wrapResult = false)
    public PluginHttpResponse polls(PluginHttpRequest request) {
        return bridge(request, body -> service.polls(body.get("players") instanceof List<?> players ? players.stream().map(String::valueOf).toList() : List.of()));
    }
    @PluginHttpEndpoint(method = "POST", path = "/bridge/menu", wrapResult = false)
    public PluginHttpResponse menu(PluginHttpRequest request) { return bridge(request, body -> service.menu(text(body, "uuid"))); }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/scan/start", wrapResult = false)
    public PluginHttpResponse scan(PluginHttpRequest request) { return bridge(request, body -> service.startScan(text(body, "uuid"))); }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/scan/poll", wrapResult = false)
    public PluginHttpResponse poll(PluginHttpRequest request) { return bridge(request, body -> service.pollScan(text(body, "uuid"), text(body, "ticket"))); }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/scan/forget", wrapResult = false)
    public PluginHttpResponse forget(PluginHttpRequest request) { return bridge(request, body -> service.forget(text(body, "uuid"))); }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/check", wrapResult = false)
    public PluginHttpResponse check(PluginHttpRequest request) { return bridge(request, body -> service.check(text(body, "uuid"))); }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/kits", wrapResult = false)
    public PluginHttpResponse kits(PluginHttpRequest request) { return bridge(request, body -> Map.of("kits", kits.list())); }

    @PluginHttpEndpoint(method = "PUT", path = "/bridge/kits", wrapResult = false)
    public PluginHttpResponse saveKit(PluginHttpRequest request) { return bridge(request, body -> Map.of("kit", kits.save(body))); }

    @PluginHttpEndpoint(method = "GET", path = "/me/game-rewards", permission = "plugin:registration-provision:use")
    public PluginHttpResponse mine(PluginHttpRequest request) { return PluginHttpResponse.ok(Map.of("records", service.mine(user(request)))); }

    @PluginHttpEndpoint(method = "GET", path = "/admin/game-rewards", permission = RewardDeliveryPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse list(PluginHttpRequest request) {
        return admin(() -> service.adminList(query(request, "status", GameRewardService.REVIEW), number(query(request, "page", "1"), 100_000), number(query(request, "size", "20"), 100)));
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/game-rewards/resolve", permission = RewardDeliveryPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse resolve(PluginHttpRequest request) {
        return admin(() -> { var body = body(request); return service.resolve(text(body, "id"), text(body, "action"), text(body, "reason"), user(request)); });
    }

    private PluginHttpResponse bridge(PluginHttpRequest request, Function<Map<String, Object>, Map<String, Object>> action) {
        String token = request.headers().entrySet().stream().filter(entry -> "X-Reward-Token".equalsIgnoreCase(entry.getKey()) && entry.getValue().size() == 1)
                .map(entry -> entry.getValue().getFirst()).findFirst().orElse("");
        if (!access.accepts(token)) return PluginHttpResponse.rawJson(403, Map.of("message", "游戏服令牌无效或未配置"));
        try { return PluginHttpResponse.rawJson(200, action.apply(body(request))); }
        // 三连插件的限流、过期等提示是 RuntimeException 子类，文字可以直接给玩家看
        catch (RuntimeException e) { return PluginHttpResponse.rawJson(409, Map.of("message", e.getMessage() == null ? "官网暂时无法处理" : e.getMessage())); }
    }

    private static PluginHttpResponse admin(java.util.function.Supplier<Map<String, Object>> action) {
        try { return PluginHttpResponse.ok(action.get()); }
        catch (IllegalArgumentException | IllegalStateException e) { return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", String.valueOf(e.getMessage()))); }
    }

    private static Map<String, Object> body(PluginHttpRequest request) {
        try {
            String raw = request.body();
            return raw == null || raw.isBlank() ? Map.of() : JSON.readValue(raw, new TypeReference<>() { });
        } catch (java.io.IOException e) { throw new IllegalArgumentException("请求体无效"); }
    }
    private static String text(Map<String, Object> body, String key) { Object value = body.get(key); return value == null ? "" : String.valueOf(value); }
    private static String query(PluginHttpRequest request, String key, String fallback) { return request.query().getOrDefault(key, List.of(fallback)).stream().findFirst().orElse(fallback); }
    private static int number(String value, int max) { try { return Math.clamp(Integer.parseInt(value), 1, max); } catch (NumberFormatException e) { return 1; } }
    private static String user(PluginHttpRequest request) {
        if (request.principal() == null || request.principal().userId() == null) throw new IllegalStateException("请先登录");
        return String.valueOf(request.principal().userId());
    }
}

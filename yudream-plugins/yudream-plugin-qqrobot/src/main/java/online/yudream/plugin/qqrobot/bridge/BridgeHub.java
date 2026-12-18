package online.yudream.plugin.qqrobot.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import online.yudream.base.plugin.spi.ws.PluginWsSession;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.plugin.qqrobot.application.service.BindCodeService;
import online.yudream.plugin.qqrobot.application.service.BindingService;
import online.yudream.plugin.qqrobot.application.service.QqRobotException;
import online.yudream.plugin.qqrobot.application.service.GroupService;
import online.yudream.plugin.qqrobot.application.service.ItemCardRenderer;
import online.yudream.plugin.qqrobot.application.service.SettingsService;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import online.yudream.plugin.qqrobot.domain.BindingRecord;
import online.yudream.plugin.qqrobot.domain.ContainerView;
import online.yudream.plugin.qqrobot.domain.ItemView;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 桥接协议中枢。协议为 JSON 文本帧，服务端主动连入后台。
 *
 * <pre>
 * 服务端 → 后台：hello / heartbeat / bind.request / bind.verify / bind.unbind
 *                / bind.query / player.quit / player.card / inventory.render / state.report
 * 后台 → 服务端：bind.code / bind.result / bind.reboot / inventory.rendered / error
 * </pre>
 *
 * 服务端插件通过 {@code token} 查询参数鉴权；token 保存在插件密钥存储，
 * 不在日志或前端回显。
 */
public class BridgeHub {
    private online.yudream.plugin.qqrobot.application.service.WebsiteGameBinding websiteBinding;

    public void attachWebsiteBinding(online.yudream.plugin.qqrobot.application.service.WebsiteGameBinding value) {
        this.websiteBinding = value;
    }
    public static final String PATH = "/bridge";

    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, BridgeSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final Map<String, ContainerRequest> containerRequests = new ConcurrentHashMap<>();
    private record ContainerRequest(String action, int index, String sessionId) { }
    private record RenderDownload(String server, long expiry, byte[] png) {}
    private final Map<String, RenderDownload> downloads = new java.util.LinkedHashMap<>();

    private synchronized String offerDownload(String server, byte[] png) {
        long now = System.nanoTime();
        downloads.values().removeIf(download -> download.expiry() <= now);
        if (downloads.size() >= 16 || png.length > 8 * 1024 * 1024) return "";
        String ticket = java.util.UUID.randomUUID().toString();
        downloads.put(ticket, new RenderDownload(server, now + java.util.concurrent.TimeUnit.SECONDS.toNanos(60), png));
        CompletableFuture.delayedExecutor(60, java.util.concurrent.TimeUnit.SECONDS).execute(() -> {
            synchronized (this) { downloads.remove(ticket); }
        });
        return ticket;
    }

    public synchronized Optional<byte[]> takeDownload(String server, String ticket) {
        var download = downloads.get(ticket);
        if (download == null || !download.server().equals(server) || download.expiry() <= System.nanoTime()) return Optional.empty();
        downloads.remove(ticket);
        return Optional.of(download.png());
    }
    private final SettingsService settings;
    private final BindCodeService codes;
    private final BindingService bindings;
    private final GroupService groups;
    private final ItemCardRenderer items;
    private final PluginSecretStore secrets;
    private final java.util.function.Consumer<String> notice;
    private final online.yudream.plugin.qqrobot.application.service.AvatarService avatars = new online.yudream.plugin.qqrobot.application.service.AvatarService(true);

    public online.yudream.plugin.qqrobot.application.service.AvatarService avatars() { return avatars; }

    public BridgeHub(SettingsService settings, BindCodeService codes, BindingService bindings,
                     GroupService groups, ItemCardRenderer items, PluginSecretStore secrets,
                     java.util.function.Consumer<String> notice) {
        this.settings = settings;
        this.codes = codes;
        this.bindings = bindings;
        this.groups = groups;
        this.items = items;
        this.secrets = secrets;
        this.notice = notice == null ? message -> { } : notice;
		bindings.onUnbound(record -> {
			codes.cancelPlayer(record.playerName());
			broadcast("bind.invalidated", Map.of("player", record.playerName(), "uuid", record.playerUuid()));
		});
    }

    private static String digest(String token) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean authorized(String id, String supplied) {
        if (id == null || id.isBlank() || id.length() > 128 || supplied == null || supplied.length() != 43) return false;
        String expected = settings.bridgeDigest(id);
        return java.security.MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                digest(supplied).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    public synchronized Map<String, String> issueServerToken(String id, String name) {
        if (name.isBlank() || name.length() > 128 || id.length() > 128)
            throw QqRobotException.badRequest("请选择服务器或填写服务器名称");
        String key = id.isBlank() ? java.util.UUID.randomUUID().toString() : id;
        byte[] bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        settings.saveBridgeServer(key, name, digest(value));
        for (BridgeSession session : List.copyOf(sessions.values())) {
            if (session.serverId().equals(key)) {
                sessions.remove(session.id(), session);
                session.close(1008, "本服令牌已轮换");
            }
        }
        return Map.of("id", key, "name", name, "token", value);
    }

    public synchronized void authenticateAndOpen(PluginWsSession socket, String id, String name, String supplied) {
        if (!authorized(id, supplied)) {
            socket.close(4401, "服务器或令牌无效");
            return;
        }
        open(socket, id, name);
    }

    public void open(PluginWsSession socket, String serverId, String serverName) {
        BridgeSession session = new BridgeSession(socket, serverId == null || serverId.isBlank() ? socket.id() : serverId,
                serverName == null || serverName.isBlank() ? serverId : serverName);
        sessions.put(session.id(), session);
        write(session, frame("hello", Map.of(
                "sessionId", session.id(),
                "heartbeatSeconds", 25,
                "protocol", 1
        )));
        syncCommands(session);
        // 服务端接入/重连是不可见的运维事件，写入短期通知，便于其他程序确认桥接已生效。
        notice.accept("桥接|服务端已接入：" + session.serverName() + "（" + session.serverId() + "）。");
    }

    /** 服务端刚接入时补一次指令同步，避免它停在 config.yml 的旧触发词上。 */
    private void syncCommands(BridgeSession session) {
        var commands = settings.commandSettings().commands().stream()
                .filter(command -> command.enabled())
                .map(command -> Map.of("action", command.action(), "triggers", command.triggers(), "game", command.supports("game")))
                .toList();
        write(session, frame("commands.sync", Map.of("commands", commands, "chatTriggerEnabled", true,
                "bindingEnforced", settings.bindSettings().forcedServers().contains(session.serverId()),
                "kickMessage", settings.bindSettings().unboundKickMessage())));
    }

    public void syncSettings() {
        sessions.values().forEach(this::syncCommands);
    }

    public void close(String sessionId) {
        sessions.remove(sessionId);
        pending.forEach((id, future) -> {
            var request = containerRequests.get(id);
            if (request == null ? sessions.isEmpty() : sessionId.equals(request.sessionId()))
                future.completeExceptionally(new IllegalStateException("桥接连接已断开"));
        });
    }

    public void onText(String sessionId, String payload) {
        BridgeSession session = sessions.get(sessionId);
        if (session == null) {
            return;
        }
        session.touch();
        try {
            JsonNode root = mapper.readTree(payload);
            String type = text(root, "type");
            String requestId = text(root, "requestId");
            JsonNode data = root.path("data");
            switch (type) {
                case "heartbeat" -> write(session, frame("heartbeat.ack", Map.of("time", Instant.now().toString())));
                case "state.report" -> handleState(session, data);
                case "bind.request" -> handleBindRequest(session, requestId, data);
                case "bind.verify" -> handleBindVerify(session, requestId, data);
                case "bind.unbind" -> handleUnbind(session, requestId, data);
                case "bind.query" -> handleQuery(session, requestId, data);
                case "bind.admission" -> handleAdmission(session, requestId, data);
                case "player.skin" -> avatars.remember(session.serverId(), text(data, "player"), text(data, "texture"), data.path("slim").asBoolean());
                case "player.quit" -> handleQuit(session, data);
                case "player.card" -> handleCard(session, data);
                case "chat.game" -> groups.relayFromGame(session.serverId(), text(data, "player"), text(data, "message"));
                case "player.presence" -> groups.relayPresence(session.serverId(), text(data, "player"),
                        text(data, "event"), session.serverName());
                case "inventory.render" -> handleInventory(session, requestId, data);
                case "inventory.error" -> handleInventoryError(session, requestId, data);
                case "papi.result" -> handlePapiResult(requestId, data);
                default -> write(session, error(requestId, "未知的桥接消息类型：" + type));
            }
        } catch (QqRobotException exception) {
            write(session, error(null, exception.getMessage()));
        } catch (Exception exception) {
            write(session, error(null, "桥接消息处理失败：" + exception.getMessage()));
        }
    }

    /** 服务端找不到在线玩家等失败：把错误交给等待方，避免请求一直挂到超时。 */
    private void handleInventoryError(BridgeSession session, String requestId, JsonNode data) {
        String id = requestId.isBlank() ? text(data, "requestId") : requestId;
        var request = containerRequests.get(id);
        if (request == null || !session.id().equals(request.sessionId())) return;
        CompletableFuture<JsonNode> future = id.isBlank() ? null : pending.remove(id);
        if (future != null) {
            ObjectNode result = mapper.createObjectNode();
            result.put("ok", false);
            result.put("message", text(data, "message"));
            future.complete(result);
        }
    }

    /**
     * 后台向服务端查询 PlaceholderAPI 占位符，用于模板变量联动。
     * 返回 {@code placeholder → 值}；未安装 PAPI 时值为空串。
     */
    public Map<String, String> queryPlaceholders(String player, List<String> placeholders, long timeoutMillis) {
        Map<String, String> empty = Map.of();
        if (player == null || player.isBlank() || placeholders == null || placeholders.isEmpty()
                || sessions.isEmpty()) {
            return empty;
        }
        String requestId = java.util.UUID.randomUUID().toString();
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.put(requestId, future);
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("requestId", requestId);
        data.put("player", player);
        data.put("placeholders", placeholders);
        // 广播给所有服务端：只有玩家所在的那台会返回非空值，其它返回空表。
        broadcast("papi.query", data);
        try {
            JsonNode result = future.get(Math.max(1000, timeoutMillis), java.util.concurrent.TimeUnit.MILLISECONDS);
            Map<String, String> values = new java.util.LinkedHashMap<>();
            result.path("values").fields().forEachRemaining(entry ->
                    values.put(entry.getKey(), entry.getValue().asText("")));
            return values;
        } catch (Exception exception) {
            return empty;
        } finally {
            pending.remove(requestId);
        }
    }

    private void handlePapiResult(String requestId, JsonNode data) {
        String id = requestId.isBlank() ? text(data, "requestId") : requestId;
        if (containerRequests.containsKey(id)) return;
        CompletableFuture<JsonNode> future = id.isBlank() ? null : pending.remove(id);
        if (future != null) {
            future.complete(data);
        }
    }

    public List<Map<String, Object>> snapshot() {
        return sessions.values().stream().map(session -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("sessionId", session.id());
            row.put("serverId", session.serverId());
            row.put("serverName", session.serverName());
            row.put("connectedAt", session.connectedAt().toString());
            row.put("lastSeen", session.lastSeen().toString());
            row.putAll(session.stateSnapshot());
            return row;
        }).toList();
    }

    public Optional<BridgeSession> session(String serverId) {
        return sessions.values().stream().filter(session -> session.serverId().equals(serverId)).findFirst();
    }

    public void relayFromGroup(String groupId, String connectionId, String sender, String message) {
        if (connectionId == null || message.startsWith("/") || message.length() > 240
                || message.matches("(?i)G?[0-9]{4,12}")) return;
        settings.configuredGroup(groupId).filter(group -> group.enabled() && !group.relayServerId().isBlank()
                && connectionId.equals(group.relayConnectionId()))
                .flatMap(group -> session(group.relayServerId()))
                .ifPresent(target -> write(target, frame("chat.qq",
                        Map.of("message", "[QQ群] " + sender + "：" + message))));
    }

    public void broadcast(String type, Map<String, Object> data) {
        String payload = frame(type, data);
        sessions.values().forEach(session -> write(session, payload));
    }

    public boolean kick(String serverId, String playerName, String message) {
        return session(serverId).map(session -> {
            try {
                sendKick(session, playerName, message);
                return true;
            } catch (RuntimeException exception) {
                return false;
            }
        }).orElse(false);
    }

    /** 下发一次踢出结果：{@code target} 为「角色@服务器」，{@code error} 为空表示已下发。 */
    public record KickDispatch(String target, String error) {
        public boolean sent() {
            return error == null || error.isBlank();
        }
    }

    /**
     * 在所有上报该角色在线（state.report 的 onlinePlayers）的桥接会话上踢出该角色。
     * 没有上报在线名单的会话不会被盲发，避免把离线角色报告成「已踢出」。
     */
    public List<KickDispatch> kickOnline(String playerName, String message) {
        List<KickDispatch> results = new ArrayList<>();
        if (!KICKABLE_NAME.matcher(playerName == null ? "" : playerName).matches()) {
            return results;
        }
        for (BridgeSession session : sessions.values()) {
            if (!hasPlayer(session, playerName)) continue;
            String target = playerName + "@" + (session.serverName() == null || session.serverName().isBlank()
                    ? session.serverId() : session.serverName());
            if (!session.open()) {
                results.add(new KickDispatch(target, "桥接会话已断开"));
                continue;
            }
            try {
                sendKick(session, playerName, message);
                results.add(new KickDispatch(target, ""));
            } catch (RuntimeException exception) {
                results.add(new KickDispatch(target, exception.getClass().getSimpleName()));
            }
        }
        return results;
    }

    /** 游戏角色名白名单：踢出经控制台命令执行，名字必须不能夹带命令参数。 */
    static final java.util.regex.Pattern KICKABLE_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9_]{1,16}");

    /**
     * 服务端桥接客户端（YG-WebStats）只执行 command.run，不处理 bind.reboot；
     * 两者都发：command.run 以控制台 {@code kick} 立即踢出，bind.reboot 留给实现了该帧的客户端。
     */
    private void sendKick(BridgeSession session, String playerName, String message) {
        String reason = message == null ? "" : message.replace('\n', ' ').replace('\r', ' ').strip();
        session.send(frame("bind.reboot", Map.of("player", playerName, "message", reason)));
        if (KICKABLE_NAME.matcher(playerName == null ? "" : playerName).matches()) {
            session.send(frame("command.run", Map.of("player", playerName,
                    "command", reason.isEmpty() ? "kick " + playerName : "kick " + playerName + " " + reason)));
        }
    }

    public boolean renameCard(String serverId, String groupId, String playerName, String card) {
        return session(serverId).map(session -> {
            write(session, frame("group.card", Map.of("groupId", groupId, "player", playerName, "card", card)));
            return true;
        }).orElse(false);
    }

    private void handleState(BridgeSession session, JsonNode data) {
        // Each state report is a new measurement. An unavailable sample expires the previous value.
        for (String key : List.of("systemCpu", "processCpu", "heapUsedMiB", "heapMaxMiB", "processRssMiB")) {
            if (!data.hasNonNull(key)) session.state(key, null);
        }
        data.fields().forEachRemaining(entry -> {
            JsonNode value = entry.getValue();
            Object plain = value.isNumber() ? value.numberValue()
                    : value.isBoolean() ? value.booleanValue()
                    : value.isTextual() ? value.textValue() : mapper.convertValue(value, Object.class);
            session.state(entry.getKey(), plain);
        });
    }

    private synchronized void handleBindRequest(BridgeSession session, String requestId, JsonNode data) {
		String player = BindingService.normalizePlayer(text(data, "player"), settings.bindSettings().restrictChineseNames());
		if (playerBinding(data).isPresent()) {
			handleQuery(session, requestId, data);
			return;
		}
        BindSettings current = settings.bindSettings();
        String uuid = trustedUuid(data);
        BindCodeService.PendingCode code = uuid.isBlank()
                ? codes.issue(player, session.serverId(), "", "", current)
                : codes.forAdmission(player, uuid, session.serverId(), current);
        write(session, frame("bind.code", Map.of(
                "requestId", nullToEmpty(requestId),
                "player", player,
                "code", code.code(),
                "expiresAt", code.expiresAt().toString(),
                "commonPrefix", current.commonPrefix(),
                "keyword", current.bindKeyword(),
                // 踢出文案由后台统一渲染，服务端只负责显示：管理员改模板即可改玩家看到的提示。
                "kickMessage", redeemInstruction(current, code.code(), player)
        )));
    }

    private synchronized void handleAdmission(BridgeSession session, String requestId, JsonNode data) {
        if (requestId.isBlank()) return;
        var decision = evaluateAdmission(text(data, "player"), trustedUuid(data), session.serverId());
        write(session, frame("bind.admission.result", Map.of("requestId", requestId,
                "allowed", decision.allowed(), "message", decision.message())));
    }

    public AdmissionDecision proxyAdmission(String player, String uuid, String serverId) {
        if (!settings.bindSettings().isForced(serverId)) {
            bindings.observePlayer(BindingService.canonicalUuid(uuid), player);
            return groupEntryRefusal(BindingService.canonicalUuid(uuid)).map(reason -> new AdmissionDecision(false, reason))
                    .orElseGet(() -> new AdmissionDecision(true, ""));
        }
        return evaluateAdmission(player, BindingService.canonicalUuid(uuid), serverId);
    }

    public record AdmissionDecision(boolean allowed, String message) {}

    /** 「在 QQ 群内才能进服」：所有服务器都检查，不只是强制绑定的；关闭时不查询。 */
    private Optional<String> groupEntryRefusal(String uuid) {
        if (!settings.bindSettings().groupEntryRequired()) return Optional.empty();
        if (uuid.isBlank()) return Optional.of("服务器暂时无法验证游戏身份，请联系管理员。");
        try {
            if (websiteBinding == null) throw QqRobotException.unavailable("官网账号服务暂不可用");
            return websiteBinding.entryRefusal(uuid);
        } catch (RuntimeException | LinkageError error) {
            return Optional.of("暂时无法确认你的账号与 QQ 群状态，请稍后重试。");
        }
    }

    private synchronized AdmissionDecision evaluateAdmission(String player, String uuid, String serverId) {
        var existing = bindings.observePlayer(uuid, player);
        if (!uuid.isBlank() && websiteBinding != null) {
            try {
                var primary = websiteBinding.primaryAdmission(player, uuid);
                if (primary.isPresent()) return new AdmissionDecision(primary.get(), primary.get() ? ""
                        : websiteBinding.lockedMessage(uuid).or(() -> groupEntryRefusal(uuid))
                                .orElse("官网主号当前未获准入，请返回官网查看审核状态。"));
            } catch (RuntimeException | LinkageError error) {
                return new AdmissionDecision(false, "官网主号审核暂不可用，请稍后重试。");
            }
        }
        var groupEntry = groupEntryRefusal(uuid);
        if (groupEntry.isPresent()) return new AdmissionDecision(false, groupEntry.get());
        if (existing.isPresent() && websiteBinding != null && !websiteBinding.reviewAllows(existing.get())) {
            return new AdmissionDecision(false, "当前账号尚未通过官网注册审核，请返回官网查看审核状态。");
        }
        boolean allowed = existing.isPresent();
        String websiteHint = "";
        if (!allowed && !uuid.isBlank() && websiteBinding != null) {
            try {
                allowed = websiteBinding.initialBinding(player, uuid, serverId).isPresent();
            } catch (QqRobotException exception) {
                websiteHint = "\n§c" + exception.getMessage();
            } catch (RuntimeException exception) {
                websiteHint = "\n§c官网身份暂不可查询，请稍后重试。";
            }
        }
        String message = "";
        if (!allowed) {
            BindSettings current = settings.bindSettings();
            if (uuid.isBlank()) {
                message = "§c服务器暂时无法验证游戏身份，请联系管理员。";
            } else {
                message = renderMessage(current.unboundKickMessage(), "", player).replace("#code", "")
                        + "\n§f新玩家请在官网完成注册和 QQ 验证。";
                if (BindSettings.MODE_DUAL.equals(current.bindMode())) {
                    try {
                        var code = codes.forAdmission(player, uuid, serverId, current);
                        message = redeemInstruction(current, code.code(), player)
                                + "\n§f新玩家也可在官网完成注册和 QQ 验证。";
                    } catch (QqRobotException exception) {
                        message += "\n§c" + exception.getMessage();
                    }
                }
            }
        }
        return new AdmissionDecision(allowed, message + websiteHint);
    }

    private static String trustedUuid(JsonNode data) {
        String uuid = text(data, "uuid");
        return data.path("trustedIdentity").asBoolean(false)
                && uuid.matches("(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
                ? uuid.toLowerCase(java.util.Locale.ROOT) : "";
    }

    private Optional<BindingRecord> playerBinding(JsonNode data) {
        if (data.has("uuid")) return bindings.findByPlayerUuid(trustedUuid(data));
        return bindings.findByPlayer(text(data, "player"));
    }

    /**
     * 玩家进服被拦时看到的完整提示。模板里写了 {@code #code} 就只做替换，
     * 没写就把验证码和「在群里发送」的说明追加在后面，避免旧配置漏掉验证码。
     */
    private String redeemInstruction(BindSettings bind, String code, String player) {
        String template = bind.unboundKickMessage() == null ? "" : bind.unboundKickMessage();
        String rendered = renderMessage(template, "", player).replace("#code", code);
        if (template.contains("#code") && bind.noKeywordMode()) {
            return rendered;
        }
        var commands = settings.commandSettings();
        var triggers = commands.command(online.yudream.plugin.qqrobot.domain.CommandSettings.ACTION_BIND).triggers();
        String prefix = commands.prefixRequired() ? commands.prefixes().stream().findFirst().orElse("") : "";
        String message = bind.noKeywordMode() ? code : prefix + triggers.stream().findFirst().orElse(bind.bindKeyword()) + " " + code;
        String hint = "&8[&a!&8] &f请加入 QQ 群并发送：&a" + message
                + "\n&8[&a!&8] &7" + bind.codeTtlMinutes() + " 分钟内有效，发送后重新进入服务器即可。";
        return rendered + (rendered.isBlank() ? "" : "\n") + hint.replace('&', '§');
    }

    /** 该验证码是否由一个已连入的服务端签发、且尚未兑换。 */
    public Optional<BindCodeService.PendingCode> pendingCode(String rawCode) {
        if (codes == null || rawCode == null || rawCode.isBlank()) {
            return Optional.empty();
        }
		return codes.peek(rawCode).filter(code -> !code.serverId().isBlank() && code.socialId().isBlank());
    }

    /**
     * 群内兑换验证码：服务端在玩家进服时签发验证码，玩家把它发到群里完成绑定。
     *
     * <p>与 {@link #handleBindVerify} 的方向相反：那条是「群里拿码、游戏内兑」，
     * 这条是「游戏内拿码、群里兑」。两条共用同一份 {@link BindCodeService}，
     * 一个码只能被兑走一次，先到的方向生效。</p>
     *
     * <p>兑换成功后立刻向签发该码的服务端推送 {@code bind.released}，
     * 服务端据此把玩家标记为已绑定并放行。</p>
     *
     * @return 空表示没有这个待兑换的验证码，调用方应继续按普通指令处理
     */
	public Optional<RedeemResult> redeem(String rawCode, String socialId, String socialName,
			String groupId, String connectionId) {
		return redeem(rawCode, socialId, socialName, groupId, connectionId, "");
	}

	public synchronized Optional<RedeemResult> redeem(String rawCode, String socialId, String socialName,
			String groupId, String connectionId, String protocol) {
		if (socialId == null || socialId.isBlank()) {
			return Optional.of(new RedeemResult(false, "无法识别发送者身份，请重新发送验证码。", "", ""));
		}
		return codes.takeFromServer(rawCode).map(value -> completeBinding(value, socialId, socialName,
				groupId, connectionId, protocol, value.serverId(), value.playerUuid()));
	}

	/** 仅显式信任模式允许消息身份直接认领玩家名；双向模式必须完成验证码确认。 */
	public synchronized RedeemResult bindTrusted(String player, String socialId, String groupId,
			String connectionId, String protocol) {
		BindSettings current = settings.bindSettings();
		if (!BindSettings.MODE_TRUST.equals(current.bindMode())) {
			throw QqRobotException.conflict("双向模式须在游戏中确认验证码");
		}
		var value = new BindCodeService.PendingCode("", player, "", socialId, "", groupId,
				connectionId, Instant.now(), current, protocol);
		return completeBinding(value, socialId, "", groupId, connectionId, protocol, "", "");
	}

	private RedeemResult completeBinding(BindCodeService.PendingCode value, String socialId, String socialName,
			String groupId, String connectionId, String protocol, String serverId, String uuid) {
		BindingService.BindOutcome outcome;
		BindSettings current = settings.bindSettings();
		try {
			if (websiteBinding != null && !websiteBinding.reviewAllows(socialId, protocol, connectionId, groupId)) {
                throw QqRobotException.conflict("请先关联官网账号并通过注册审核");
            }
            outcome = bindings.bindWithResult(socialId, socialName, value.playerName(), serverId,
					groupId, connectionId, protocol, uuid);
		} catch (QqRobotException exception) {
			return new RedeemResult(false, renderMessage(current.bindFailMessage(), socialId, value.playerName())
					.replace("#why", exception.getMessage()), value.playerName(), socialId);
		}
		BindingRecord record = outcome.record();
		codes.cancelPlayer(record.playerName());
		String message = renderMessage(current.bindSuccessMessage(), record.socialId(), record.playerName());
		broadcast("bind.released", Map.of("player", record.playerName(), "socialId", record.socialId(),
				"socialName", record.socialName(), "message", message));
		// Persistence has succeeded. Delivery/card failures must never restore the code or repeat rewards.
		if (outcome.created()) {
			try {
				runBindCommandsOn(serverId, record.playerName(), record.socialId(), record.socialName());
				syncCard(record);
			} catch (RuntimeException exception) {
				notice.accept("绑定|绑定已保存，但成功联动未完成，请检查服务端与消息连接。");
			}
		}
		return new RedeemResult(true, message, record.playerName(), record.socialId());
	}

    public synchronized void unlinkSiteAlt(Long owner, String player) {
        var row = bindings.siteRecords(owner).stream().filter(record -> record.playerName().equalsIgnoreCase(player))
                .findFirst().orElseThrow(() -> QqRobotException.notFound("找不到这个小号"));
        unbindOwned(row.socialId(), row.protocol(), row.connectionId(), row.groupId(), row.playerName());
    }

    public synchronized void bindSiteAlt(Long owner, String player) {
        var outcome = websiteBinding.addProfile(owner, player);
        if (outcome.created()) {
            try { syncCard(outcome.record()); }
            catch (RuntimeException error) { notice.accept("绑定|绑定已保存，群名片同步未完成"); }
        }
    }

    private void syncCard(BindingRecord record) {
		if (groups != null && settings.bindSettings().renameOnBindSuccess()) {
			groups.syncCard(record.connectionId(), record.groupId(), record.socialId(), "", Map.of(), bindings, true);
		}
	}

    /** 兑换结果；{@code success=false} 时 {@code message} 是给群的失败文案。 */
    public record RedeemResult(boolean success, String message, String player, String socialId) {
    }

    private void runBindCommandsOn(String serverId, String player, String socialId, String socialName) {
        session(serverId).ifPresent(target -> runBindCommands(target, player, socialId, socialName));
    }

	private synchronized void handleBindVerify(BridgeSession session, String requestId, JsonNode data) {
		String player = text(data, "player");
		var pendingCode = codes.takeForPlayer(text(data, "code"), player, session.serverId());
		if (pendingCode.isEmpty()) {
			write(session, frame("bind.result", Map.of("requestId", nullToEmpty(requestId), "action", "bind",
					"success", false, "player", player, "message", "绑定码无效、已过期或与玩家不匹配")));
			return;
		}
		var value = pendingCode.get();
		RedeemResult result = completeBinding(value, value.socialId(), value.socialName(), value.groupId(),
				value.connectionId(), value.protocol(), session.serverId(), trustedUuid(data));
		write(session, frame("bind.result", Map.of("requestId", nullToEmpty(requestId), "action", "bind",
				"success", result.success(), "player", result.player(), "socialId", result.socialId(),
				"message", result.message())));
	}

    /**
     * 绑定成功联动命令：后台配置里每行一条，{@code $player/$account/$name}
     * 由服务端替换后以控制台身份执行。只在绑定的那台服务器上跑，避免多服重复发奖。
     */
    private void runBindCommands(BridgeSession session, String player, String socialId, String socialName) {
        for (String command : settings.bindSettings().bindSuccessCommands()) {
            if (command == null || command.isBlank()) {
                continue;
            }
            Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("command", command);
            data.put("player", player);
            data.put("socialId", socialId);
            data.put("socialName", socialName);
            write(session, frame("command.run", data));
        }
    }

	public synchronized Optional<BindingRecord> unbindOwned(String socialId, String protocol,
			String connectionId, String groupId, String player) {
		if (!settings.bindSettings().allowUnbind()) throw QqRobotException.conflict("管理员已关闭解绑");
		var removed = bindings.unbindOwned(socialId, protocol, connectionId, groupId, player);
		removed.ifPresent(record -> {
			try { syncCard(record); }
			catch (RuntimeException exception) { notice.accept("解绑|绑定已解除，但群名片同步未完成。"); }
		});
		return removed;
	}

	private synchronized void handleUnbind(BridgeSession session, String requestId, JsonNode data) {
		String player = text(data, "player");
		BindSettings current = settings.bindSettings();
		if (!current.allowUnbind()) {
			write(session, frame("bind.result", Map.of("requestId", nullToEmpty(requestId), "action", "unbind",
					"player", player, "success", false, "message", "管理员已关闭解绑")));
			return;
		}
		// The authenticated game bridge proves its actual player; it cannot nominate a QQ owner.
		var previous = bindings.findByPlayerUuid(trustedUuid(data));
        boolean removed = false;
        try {
            if (previous.isPresent()) {
                var row = previous.get();
                removed = unbindOwned(row.socialId(), row.protocol(), row.connectionId(), row.groupId(), row.playerName()).isPresent();
            }
        } catch (QqRobotException error) {
            write(session, frame("bind.result", Map.of("requestId", nullToEmpty(requestId), "action", "unbind",
                    "player", player, "success", false, "message", error.getMessage())));
            return;
        }
		write(session, frame("bind.result", Map.of("requestId", nullToEmpty(requestId), "action", "unbind",
				"player", player, "success", removed,
				"message", renderMessage(removed ? current.unbindSuccessMessage() : current.unbindFailMessage(),
				previous.map(BindingRecord::socialId).orElse(""), player)
						.replace("#why", removed ? "" : "未找到绑定记录"))));
	}

    private void handleQuery(BridgeSession session, String requestId, JsonNode data) {
        String player = text(data, "player");
        var record = playerBinding(data);
        ObjectNode result = mapper.createObjectNode();
        result.put("requestId", nullToEmpty(requestId));
        result.put("player", player);
        result.put("bound", record.isPresent());
        record.ifPresent(value -> {
            result.put("socialId", value.socialId());
            result.put("socialName", value.socialName());
            result.put("boundAt", value.boundAt().toString());
        });
        write(session, frame("bind.status", mapper.convertValue(result, Map.class)));
    }

    private void handleQuit(BridgeSession session, JsonNode data) {
        String groupId = text(data, "groupId");
        String player = text(data, "player");
        String connectionId = text(data, "connectionId");
        groups.notifyQuit(connectionId, groupId, player);
    }

    private void handleCard(BridgeSession session, JsonNode data) {
        String groupId = text(data, "groupId");
        String player = text(data, "player");
        String connectionId = text(data, "connectionId");
        groups.notifyCard(connectionId, groupId, player);
    }

    private void handleInventory(BridgeSession session, String requestId, JsonNode data) {
        String title = text(data, "title");
        String subtitle = text(data, "subtitle");
        String skin = text(data, "skin");
        if (!skin.isBlank() && !skin.startsWith("data:image/")) {
            String texture = text(data, "skinTexture");
            if (!texture.isEmpty()) avatars.remember(session.serverId(), skin, texture, data.path("slim").asBoolean());
            skin = avatars.views(session.serverId(), skin);
        }
        List<ItemView> items = new ArrayList<>();
        JsonNode array = data.path("items");
        if (array.isArray()) {
            for (JsonNode node : array) {
                items.add(readItem(node));
            }
        }
        List<ContainerView> containers = new ArrayList<>();
        JsonNode reported = data.path("containers");
        if (reported.isArray()) {
            for (JsonNode node : reported) {
                List<ItemView> contents = new ArrayList<>();
                node.path("items").forEach(line -> contents.add(readItem(line)));
                containers.add(new ContainerView(text(node, "kind"), text(node, "label"),
                        text(node, "slot"), contents).normalized());
            }
        }
        String frameId = requestId.isBlank() ? text(data, "requestId") : requestId;
        ContainerRequest request = containerRequests.get(frameId);
        if (request != null && !session.id().equals(request.sessionId())) return;
        if (request != null && "shulker".equals(request.action()) && request.index() == 0) {
            List<ContainerView> boxes = containers.stream().filter(box -> "shulker".equals(box.kind())).toList();
            CompletableFuture<JsonNode> waiting = pending.get(frameId);
            if (waiting != null) {
                ObjectNode result = mapper.createObjectNode();
                result.put("ok", !boxes.isEmpty());
                result.put("message", "该玩家背包中未发现潜影盒。");
                var options = result.putArray("choices");
                boxes.forEach(box -> options.add(box.label() + " · " + box.sourceSlot()));
                if (boxes.isEmpty()) { waiting.complete(result); return; }
                var icons = new ArrayList<ItemView>();
                for (var node : reported) if ("shulker".equals(text(node, "kind"))) {
                    String id = text(node, "itemId");
                    icons.add(new ItemView(id.isBlank() ? "minecraft:shulker_box" : id, 1, 0, 0,
                            "", List.of(), List.of(), text(node, "icon"), "common", 0, List.of()).normalized());
                }
                this.items.shulkerChoices(boxes, icons).whenComplete((image, error) -> {
                    if (error == null && image != null) result.put("image", "base64://" + Base64.getEncoder().encodeToString(image.content()));
                    waiting.complete(result);
                });
            }
            return;
        }
        this.items.inventory(title, items, skin, subtitle, containers).whenComplete((image, error) -> {
            if (error != null || image == null || image.content() == null) {
                write(session, error(requestId, "物品渲染失败"));
                handleInventoryError(session, frameId, mapper.createObjectNode().put("message", "物品渲染失败，请检查消息渲染能力。"));
                return;
            }
            String frameRequestId = requestId.isBlank() ? text(data, "requestId") : requestId;
            // 后台主动发起的请求：唤醒等待方，由 QQ 侧直接发图。
            CompletableFuture<JsonNode> waiting = request == null ? null : pending.remove(frameRequestId);
            if (waiting != null) {
                ObjectNode result = mapper.createObjectNode();
                result.put("ok", true);
                result.put("title", title);
                result.put("image", "base64://" + Base64.getEncoder().encodeToString(image.content()));
                waiting.complete(result);
                return;
            }
            if (request != null) return;
            if (data.path("downloadPng").asBoolean(false)) {
                String ticket = offerDownload(session.serverId(), image.content());
                write(session, ticket.isEmpty() ? error("", "图片过大或下载繁忙，请稍后重试")
                        : frame("inventory.rendered", Map.of("ticket", ticket, "title", title, "requestId", frameRequestId)));
            } else if (image.content().length <= 300 * 1024) {
                write(session, frame("inventory.rendered", Map.of("image", "base64://" + Base64.getEncoder().encodeToString(image.content()),
                        "title", title, "requestId", frameRequestId)));
            } else {
                write(session, error("", "请升级游戏服桥接插件后接收大图"));
            }
        });
    }

    /**
     * 后台主动向服务端要一份容器快照（玩家在 QQ 里发「背包」「潜影盒 2」）。
     *
     * <p>与服务端主动上报的 {@code inventory.render} 走同一条渲染管线，
     * 区别只是数据来源：这里由后台发起、等待某一台服务器上的在线玩家数据。
     * 玩家不在已连接的服务端时返回空 Optional，由调用方回一句提示。</p>
     *
     * @param action {@code inventory} / {@code ender_chest} / {@code shulker}
     * @param index  潜影盒序号，0 表示全部
     */
    public Optional<PendingRender> requestContainer(String player, String action, int index) {
        return requestContainer(player, "", action, index);
    }

    public Optional<PendingRender> requestContainer(String player, String uuid, String action, int index) {
        return requestContainer(player, uuid, action, index, "");
    }

    public Optional<PendingRender> requestContainer(String player, String uuid, String action, int index, String serverId) {
        String type = switch (action) {
            case "inventory" -> "inventory";
            case "ender_chest" -> "ender_chest";
            case "shulker" -> "shulker";
            default -> "";
        };
        if (type.isBlank() || player == null || player.isBlank()) {
            return Optional.empty();
        }
        for (BridgeSession session : sessions.values().stream()
                .filter(session -> serverId.isBlank() || serverId.equals(session.serverId()))
                .sorted(java.util.Comparator.comparing(session -> !hasPlayer(session, player))).toList()) {
            if (!session.open()) continue;
            Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("player", player);
            data.put("uuid", uuid);
            data.put("type", type);
            data.put("index", index);
            String requestId = java.util.UUID.randomUUID().toString();
            CompletableFuture<JsonNode> future = new CompletableFuture<>();
            containerRequests.put(requestId, new ContainerRequest(action, index, session.id()));
            pending.put(requestId, future);
            future.orTimeout(25, java.util.concurrent.TimeUnit.SECONDS).whenComplete((value, error) -> {
                pending.remove(requestId, future);
                containerRequests.remove(requestId);
            });
            write(session, frame("inventory.request", withRequestId(data, requestId)));
            return Optional.of(new PendingRender(requestId, session.serverName(), future));
        }
        return Optional.empty();
    }

    private static boolean hasPlayer(BridgeSession session, String player) {
        Object online = session.state("onlinePlayers");
        if (!(online instanceof Iterable<?> names)) return false;
        for (Object name : names) {
            if (player.equalsIgnoreCase(String.valueOf(name))) return true;
            if (name instanceof Map<?, ?> row && player.equalsIgnoreCase(String.valueOf(row.get("name")))) return true;
        }
        return false;
    }

    public Optional<PendingRender> requestContainer(String player, String action) {
        return requestContainer(player, action, 0);
    }

    private static Map<String, Object> withRequestId(Map<String, Object> data, String requestId) {
        Map<String, Object> value = new java.util.LinkedHashMap<>(data);
        value.put("requestId", requestId);
        return value;
    }

    /** 等待服务端返回图片字节；超时由调用方决定回什么文案。 */
    public record PendingRender(String requestId, String serverName, CompletableFuture<JsonNode> future) {
    }

    private ItemView readItem(JsonNode node) {
        List<String> lore = new ArrayList<>();
        node.path("lore").forEach(line -> lore.add(line.asText()));
        List<String> enchants = new ArrayList<>();
        node.path("enchantments").forEach(line -> enchants.add(line.asText()));
        List<ItemView> container = new ArrayList<>();
        node.path("container").forEach(line -> container.add(readItem(line)));
        return new ItemView(text(node, "id"), node.path("count").asInt(1), node.path("damage").asInt(0),
                node.path("maxDamage").asInt(0), text(node, "name"), lore, enchants, text(node, "icon"),
                text(node, "rarity"), node.path("customModelData").asInt(0), container).normalized();
    }

    private String renderMessage(String template, String socialId, String player) {
        String value = template == null ? "" : template;
        value = value.replace("#account", socialId == null ? "" : socialId).replace("#name", player == null ? "" : player);
        return value.replace('&', '§');
    }

    private void write(BridgeSession session, String payload) {
        try {
            session.send(payload);
        } catch (RuntimeException ignored) {
            // 断线写失败由宿主关闭会话，下一次 snapshot/close 会清理。
        }
    }

    private String error(String requestId, String message) {
        return frame("error", Map.of("requestId", nullToEmpty(requestId), "message", message == null ? "" : message));
    }

    private String frame(String type, Map<String, Object> data) {
        try {
            return mapper.writeValueAsString(Map.of("type", type, "data", data, "time", Instant.now().toString()));
        } catch (Exception exception) {
            return "{\"type\":\"error\",\"data\":{\"message\":\"序列化失败\"}}";
        }
    }

    private static String text(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isMissingNode() || value.isNull() ? "" : value.asText("");
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}

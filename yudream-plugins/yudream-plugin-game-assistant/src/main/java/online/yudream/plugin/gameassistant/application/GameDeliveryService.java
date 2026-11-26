package online.yudream.plugin.gameassistant.application;

import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.base.plugin.spi.system.render.*;
import online.yudream.plugin.gameassistant.domain.GameInputs;
import online.yudream.plugin.gameassistant.infrastructure.GameScreenshotValidator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

public final class GameDeliveryService implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(GameDeliveryService.class.getName());
    private static final Pattern LINK = Pattern.compile("https?://(?:(?:www\\.)?xiaoheihe\\.cn/app/topic/game/(?:pc/)?|store\\.steampowered\\.com/app/)([1-9][0-9]{0,9})(?=[/\\s?#\\\"'<>）。，、]|$)", Pattern.CASE_INSENSITIVE);
    private final SteamGameService steam;
    private final EpicFreeGameService epic;
    private final GameSettingsService settings;
    private final PluginMessagingService messaging;
    private final PluginRenderService render;
    private final PluginTemplateRenderService templates;
    private final ExecutorService workers = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16), Thread.ofPlatform().daemon().name("game-assistant-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
    private final Map<String, Long> seen = new LinkedHashMap<>();
    private final Map<String, Long> lastPreview = new LinkedHashMap<>();
    private volatile boolean active = true;

    public GameDeliveryService(SteamGameService steam, EpicFreeGameService epic, GameSettingsService settings,
            PluginMessagingService messaging, PluginRenderService render, PluginTemplateRenderService templates) {
        this.steam = steam; this.epic = epic; this.settings = settings; this.messaging = messaging; this.render = render; this.templates = templates;
    }

    public void command(PluginCommandContext command, boolean preview, boolean epicQuery) {
        try {
            workers.execute(() -> {
                try {
                    var global = settings.get();
                    GameResult result;
                    if (epicQuery) {
                        if (!global.epicEnabled()) throw new IllegalStateException("管理员已暂停 Epic 查询");
                        if (command.arguments().size() > 1) throw new IllegalArgumentException("用法：/epic [地区，如 CN 或 US]");
                        result = epic.query(command.arguments().isEmpty() ? global.defaultCountry() : command.arguments().getFirst(), true);
                    } else {
                        if (!global.steamEnabled()) throw new IllegalStateException("管理员已暂停 Steam 查询");
                        ParsedCommand parsed = parseCommand(command.arguments(), global.defaultCountry(), preview);
                        result = steam.query(parsed.game, parsed.mode, parsed.country);
                    }
                    sendText(command.event(), result.text());
                    if (preview && result.data().get("appId") instanceof String appId) sendPreview(command.event(), appId);
                    if (epicQuery) sendEpicCard(command.event(), result);
                } catch (RuntimeException error) {
                    if (active && !Thread.currentThread().isInterrupted()) safeText(command.event(), error.getMessage() == null ? "游戏查询暂时不可用，请稍后重试。" : error.getMessage());
                }
            });
        } catch (RejectedExecutionException error) { safeText(command.event(), "游戏查询正在处理中，请稍后再试。"); }
    }

    public record ParsedCommand(String game, String mode, String country) {}
    public static ParsedCommand parseCommand(List<String> arguments, String defaultCountry, boolean preview) {
        var args = new ArrayList<>(arguments);
        String mode = preview ? "info" : "summary", country = defaultCountry;
        if (!preview && !args.isEmpty() && Set.of("summary", "history", "regions", "info", "detailed_info").contains(args.getFirst().toLowerCase(Locale.ROOT))) mode = GameInputs.mode(args.removeFirst());
        if (!args.isEmpty() && args.getFirst().startsWith("-") && !args.getFirst().equals("--")) country = GameInputs.country(args.removeFirst().substring(1));
        if (!args.isEmpty() && args.getFirst().equals("--")) args.removeFirst();
        if (args.isEmpty()) throw new IllegalArgumentException("用法：/steamprice [history|regions|info] [-CN] 游戏名或 AppID；/小黑盒 游戏名；/epic");
        return new ParsedCommand(String.join(" ", args), mode, country);
    }

    public CompletionStage<Void> onMessage(PluginEvent event) {
        if (!active || event.connectionId() == null || event.channelId() == null || (event.command() != null && !event.command().isBlank())) return CompletableFuture.completedFuture(null);
        String content = event.content() == null ? "" : event.content().strip();
        if (content.matches("(?is)^/?(?:steamprice|steam查价|小黑盒|epic|Epic免费)(?:\\s.*)?$")) return CompletableFuture.completedFuture(null);
        if (!settings.get().steamEnabled() || !settings.group(event.connectionId(), event.channelId()).linkPreview()) return CompletableFuture.completedFuture(null);
        String appId = extractAppId(content);
        if (appId.isBlank()) appId = extractNested(event.nativeData(), 0, new int[]{0});
        if (appId.isBlank()) return CompletableFuture.completedFuture(null);
        String key = GameSettingsService.key(event.connectionId(), event.channelId());
        String identity = key + ":" + (event.messageId() == null ? event.sequence() : event.messageId());
        long now = System.currentTimeMillis();
        synchronized (seen) {
            seen.entrySet().removeIf(item -> item.getValue() < now - 600_000);
            if (seen.containsKey(identity) || now - lastPreview.getOrDefault(key, 0L) < 15_000) return CompletableFuture.completedFuture(null);
            seen.put(identity, now); lastPreview.put(key, now);
            while (seen.size() > 512) seen.remove(seen.keySet().iterator().next());
            while (lastPreview.size() > 512) lastPreview.remove(lastPreview.keySet().iterator().next());
        }
        String selected = appId;
        try {
            return CompletableFuture.runAsync(() -> {
                try { sendText(event, steam.query(selected, "info", settings.get().defaultCountry()).text()); sendPreview(event, selected); }
                catch (RuntimeException error) { LOG.log(Level.FINE, "游戏链接预览暂时不可用", error); }
            }, workers);
        } catch (RejectedExecutionException error) { return CompletableFuture.completedFuture(null); }
    }

    public static String extractAppId(String text) {
        if (text == null || text.length() > 20_000) return "";
        var match = LINK.matcher(text.replace("\\/", "/"));
        return match.find() ? match.group(1) : "";
    }
    private static String extractNested(Object value, int depth, int[] visited) {
        if (depth > 6 || ++visited[0] > 500) return "";
        if (value instanceof String text) return extractAppId(text);
        Iterable<?> children = value instanceof Map<?, ?> map ? map.values() : value instanceof Collection<?> collection ? collection : List.of();
        for (Object child : children) { String found = extractNested(child, depth + 1, visited); if (!found.isEmpty()) return found; if (visited[0] > 500) break; }
        return "";
    }

    public PluginRenderedImage screenshot(String appId) {
        var future = render.url(GameInputs.heyboxUrl(appId)).toCompletableFuture();
        try { return GameScreenshotValidator.requireContent(checkedImage(future.get(20, TimeUnit.SECONDS))); }
        catch (InterruptedException error) { future.cancel(true); Thread.currentThread().interrupt(); throw new IllegalStateException("截图已取消"); }
        catch (Exception error) { future.cancel(true); LOG.log(Level.FINE, "小黑盒详情截图未生成有效内容", error); throw new IllegalStateException("小黑盒详情截图暂时不可用，可打开结果中的详情链接"); }
    }
    private static PluginRenderedImage checkedImage(PluginRenderedImage image) {
        if (image == null || image.content().length == 0 || image.content().length > 8 * 1024 * 1024 || !Set.of("image/png", "image/jpeg", "image/webp").contains(image.contentType())) throw new IllegalStateException("截图内容不可用");
        return image;
    }
    private void sendPreview(PluginEvent event, String appId) {
        try { sendImage(event, screenshot(appId)); }
        catch (RuntimeException error) { if (active && !Thread.currentThread().isInterrupted()) safeText(event, "小黑盒详情截图暂时不可用，可打开上面的详情链接。"); }
    }
    private void sendEpicCard(PluginEvent event, GameResult result) {
        var future = templates.render("epic-free-games", result.data(), "#epic-card").toCompletableFuture();
        try { sendImage(event, checkedImage(future.get(15, TimeUnit.SECONDS))); }
        catch (InterruptedException error) { future.cancel(true); Thread.currentThread().interrupt(); }
        catch (Exception error) { future.cancel(true); LOG.fine("Epic 卡片渲染不可用，已保留文字结果"); }
    }

    @SuppressWarnings("unchecked")
    public void tick() {
        if (!active || !settings.get().epicEnabled()) return;
        var groups = settings.pushGroups();
        if (groups.isEmpty()) return;
        GameResult result = epic.query(settings.get().defaultCountry(), false);
        var games = (List<Map<String, Object>>) result.data().get("games");
        if (games.isEmpty()) return;
        String canonical = String.join("\n", games.stream().map(item -> item.get("id") + ":" + item.get("end")).sorted().toList());
        String fingerprint;
        try { fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((result.data().get("country") + canonical).getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        for (var group : groups) {
            if (!active || Thread.currentThread().isInterrupted()) return;
            if (fingerprint.equals(settings.delivered(group.connectionId(), group.channelId()))) continue;
            try {
                // The destination is always a saved administrator selection, never a model argument.
                var sent = messaging.sendToChannel(group.connectionId(), group.channelId(), new PluginMessageContent(PluginMessageContent.Type.TEXT, result.text(), null, Map.of())).toCompletableFuture().get(12, TimeUnit.SECONDS);
                if (sent == null) throw new IllegalStateException("群消息未确认发送");
                if (active) settings.delivered(group.connectionId(), group.channelId(), fingerprint);
            } catch (InterruptedException error) { Thread.currentThread().interrupt(); return; }
            catch (Exception error) { LOG.log(Level.WARNING, "Epic 群更新推送失败，下次检查重试", error); }
        }
    }

    private void sendImage(PluginEvent event, PluginRenderedImage image) { send(event, new PluginMessageContent(PluginMessageContent.Type.IMAGE, "base64://" + Base64.getEncoder().encodeToString(image.content()), null, referrer(event))); }
    private void sendText(PluginEvent event, String text) { send(event, new PluginMessageContent(PluginMessageContent.Type.TEXT, text, null, referrer(event))); }
    private void safeText(PluginEvent event, String text) { try { sendText(event, text); } catch (RuntimeException error) { LOG.fine("游戏助手回复发送失败"); } }
    private void send(PluginEvent event, PluginMessageContent content) {
        if (!active) return;
        var future = messaging.send(new PluginMessageRequest(event.connectionId(), event.platform(), event.selfId(), event.channelId(), content)).toCompletableFuture();
        try { if (future.get(12, TimeUnit.SECONDS) == null) throw new IllegalStateException("消息未确认发送"); }
        catch (InterruptedException error) { future.cancel(true); Thread.currentThread().interrupt(); throw new IllegalStateException("回复已取消"); }
        catch (Exception error) { future.cancel(true); throw new IllegalStateException("消息发送失败"); }
    }
    private static Map<String, Object> referrer(PluginEvent event) {
        var result = new LinkedHashMap<String, Object>(event.referrer());
        if (event.nativeData() instanceof Map<?, ?> data) for (String key : List.of("message_scene", "msg_id", "message_id", "event_id", "interaction_id")) if (data.get(key) != null) result.put(key, data.get(key));
        if (event.messageId() != null && !event.messageId().isBlank()) result.putIfAbsent("message_id", event.messageId());
        return result;
    }
    @Override public void close() { active = false; workers.shutdownNow(); synchronized (seen) { seen.clear(); lastPreview.clear(); } }
}

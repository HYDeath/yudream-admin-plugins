package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageContent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.*;
import java.util.concurrent.*;

/** 权限由宿主指令注册表校验；目标严格限制在指令所在群。 */
public class MuteCommandService implements AutoCloseable {
    private static final PluginLogger LOG = PluginLogger.of(MuteCommandService.class);
    private static final String CATEGORY = "禁言指令";
    private static final String USAGE = "用法：/禁言 @成员 [等级]，例如 /禁言 @成员 2；省略等级使用 1 级。Milky 也支持 /禁言 QQ号 [等级]。";
    private final AutomationPolicyService policies;
    private final FrameworkServices framework;
    private final GroupModerationService moderation;
    private final PluginDocumentStore documents;
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private final Set<String> inFlight = new HashSet<>();
    private final Map<String, Long> completed = new LinkedHashMap<>();
    private boolean closed;

    public MuteCommandService(AutomationPolicyService policies, FrameworkServices framework,
                              GroupModerationService moderation, PluginDocumentStore documents) {
        this.policies = policies; this.framework = framework; this.moderation = moderation; this.documents = documents;
    }

    public synchronized void handle(PluginCommandContext command) {
        if (closed) return;
        PluginEvent event = command.event();
        if (command.userId() == null) { reply(event, "请先绑定具有「使用群禁言指令」权限的系统账号。"); return; }
        if (!isGroup(event)) { reply(event, "禁言指令只能在目标成员所在的群内使用。"); return; }
        var policy = policies.resolve(event.connectionId(), event.channelId());
        if (!policy.enabled() || !policy.muteCommandEnabled()) { reply(event, "本群尚未开启禁言指令，请在群自动化策略中启用。"); return; }
        Target target;
        try { target = target(command); }
        catch (IllegalArgumentException error) { reply(event, error.getMessage()); return; }
        if (target.userId.equals(event.selfId()) || target.userId.equals(event.userId())) {
            reply(event, "不能通过此指令禁言机器人或自己。"); return;
        }
        var level = policy.muteCommandLevels().stream().filter(item -> item.level() == target.level).findFirst().orElse(null);
        if (level == null) {
            reply(event, "未配置禁言等级 " + target.level + "，可用等级：" + policy.muteCommandLevels().stream().map(item -> String.valueOf(item.level())).toList()); return;
        }
        String key = event.connectionId() + ":" + event.channelId() + ":" + Objects.toString(event.messageId(), UUID.randomUUID().toString());
        long now = System.currentTimeMillis();
        completed.entrySet().removeIf(item -> now - item.getValue() > TimeUnit.HOURS.toMillis(1));
        if (completed.containsKey(key) || inFlight.contains(key)) return;
        if (inFlight.size() >= 64) { reply(event, "禁言请求较多，请稍后重试。"); return; }
        inFlight.add(key);
        long seconds = level.randomSeconds();
        try {
            track(moderation.mute(event.connectionId(), event.channelId(), target.userId, seconds), 15).whenComplete((ignored, error) -> {
                synchronized (this) {
                    inFlight.remove(key);
                    if (closed) return;
                    if (error == null) {
                        if (completed.size() >= 1024) completed.remove(completed.keySet().iterator().next());
                        completed.put(key, System.currentTimeMillis());
                    }
                    audit(command, target, seconds, error);
                    if (error == null) reply(event, "已禁言指定成员：" + target.level + " 级，本次随机 " + seconds + " 秒。");
                    else {
                        LOG.error(CATEGORY, "禁言失败：connection=" + event.connectionId() + ", group=" + event.channelId() + ", target=" + target.userId, error);
                        reply(event, "禁言失败，请检查机器人群管理权限与系统日志中的「禁言指令」记录。");
                    }
                }
            });
        } catch (RuntimeException error) {
            inFlight.remove(key); audit(command, target, seconds, error);
            LOG.error(CATEGORY, "发送禁言请求失败", error);
            reply(event, "禁言请求失败，请检查机器人群管理权限与连接配置。");
        }
    }

    private Target target(PluginCommandContext command) {
        PluginEvent event = command.event();
        var mentions = new LinkedHashSet<String>();
        if (event.referrer() != null && event.referrer().get("mentions") instanceof List<?> list) {
            for (var item : list) if (item instanceof String id && !id.isBlank() && !id.equals(event.selfId())) mentions.add(id);
        }
        if (mentions.size() > 1) throw new IllegalArgumentException("每次只能指定一个成员。" + USAGE);
        var arguments = new ArrayList<String>();
        for (String arg : command.arguments()) {
            boolean mention = mentions.stream().anyMatch(id -> arg.equals("<@" + id + ">") || arg.equals("<@!" + id + ">")
                    || arg.equals("@" + id) || arg.equals("[@" + id + "]"));
            if (!mention) arguments.add(arg);
        }
        String userId;
        if (!mentions.isEmpty()) userId = mentions.iterator().next();
        else {
            if (moderation.isOfficial(event.connectionId()) || arguments.isEmpty()) throw new IllegalArgumentException("请使用 QQ 的 @成员 选择目标。" + USAGE);
            userId = arguments.removeFirst();
            if (!userId.matches("[1-9][0-9]{4,11}")) throw new IllegalArgumentException("请指定有效的成员 QQ 号。" + USAGE);
        }
        if (arguments.size() > 1) throw new IllegalArgumentException(USAGE);
        int level = 1;
        if (!arguments.isEmpty()) {
            try { level = Integer.parseInt(arguments.getFirst()); }
            catch (NumberFormatException error) { throw new IllegalArgumentException("等级必须是 1-10 的数字。" + USAGE); }
        }
        if (level < 1 || level > 10) throw new IllegalArgumentException("等级必须在 1-10 之间。");
        return new Target(userId, level);
    }

    private boolean isGroup(PluginEvent event) {
        if (event == null || event.connectionId() == null || event.channelId() == null || event.channelId().isBlank()) return false;
        Map<?, ?> data = event.nativeData() instanceof Map<?, ?> map ? map : Map.of();
        Object scene = data.get("message_scene");
        if (scene == null && event.referrer() != null) scene = event.referrer().get("message_scene");
        if (scene != null) return "group".equals(scene);
        return "group".equals(data.get("message_type")) || event.channelId().equals(Objects.toString(data.get("group_id"), ""));
    }

    private void audit(PluginCommandContext command, Target target, long seconds, Throwable error) {
        try {
            var event = command.event();
            documents.save("mute-command-audit", UUID.randomUUID().toString(), Map.of(
                    "connectionId", event.connectionId(), "channelId", event.channelId(), "operatorUserId", command.userId().toString(),
                    "operatorMessagingId", event.userId(), "targetUserId", target.userId, "level", target.level,
                    "seconds", seconds, "status", error == null ? "SENT" : "FAILED", "createdAt", System.currentTimeMillis()));
        } catch (RuntimeException errorSaving) { LOG.warn(CATEGORY, "保存禁言审计失败", errorSaving); }
    }

    private void reply(PluginEvent event, String text) {
        if (closed || event == null) return;
        try {
            track(framework.messaging().send(new PluginMessageRequest(event.connectionId(), event.platform(), event.selfId(), event.channelId(),
                    new PluginMessageContent(PluginMessageContent.Type.TEXT, text, List.of(), event.referrer() == null ? Map.of() : event.referrer()))), 20)
                    .whenComplete((result, error) -> {
                        if (error != null || result == null || result.degraded() || result.messageIds().isEmpty()) LOG.warn(CATEGORY, "禁言指令回复未交付");
                    });
        } catch (RuntimeException error) { LOG.warn(CATEGORY, "禁言指令回复失败", error); }
    }

    private <T> CompletableFuture<T> track(CompletionStage<T> stage, int seconds) {
        var future = stage.toCompletableFuture();
        pending.add(future); future.orTimeout(seconds, TimeUnit.SECONDS).whenComplete((value, error) -> pending.remove(future)); return future;
    }

    @Override public synchronized void close() {
        closed = true; for (var future : pending) future.cancel(true); pending.clear(); inFlight.clear(); completed.clear();
    }

    private record Target(String userId, int level) { }
}

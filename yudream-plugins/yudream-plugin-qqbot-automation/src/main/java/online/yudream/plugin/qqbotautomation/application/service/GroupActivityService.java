package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageContent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest;
import online.yudream.plugin.qqbotautomation.application.dto.ActivityGroupState;
import online.yudream.plugin.qqbotautomation.application.dto.ActivityMemberState;
import online.yudream.plugin.qqbotautomation.application.dto.ActivityPolicy;
import online.yudream.plugin.qqbotautomation.application.dto.ActivityRun;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityStore;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityDirectory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;

/** 消息采集、成员观察与播报用例。超时的发送结果不确定，留待人工确认，避免自动重复播报。 */
public final class GroupActivityService implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(GroupActivityService.class.getName());
    private static final long DAY = 86_400_000L;
    private static final long SYNC_RETRY = 300_000L;
    private static final int MAX_ATTEMPTS = 3;
    private final ActivityStore store;
    private final ActivityPolicyService policies;
    private final ActivityDirectory directory;
    private final FrameworkServices framework;
    private final Clock clock;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("qqbot-activity").factory());
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private final Set<String> syncing = ConcurrentHashMap.newKeySet();
    private final Set<String> ownedRuns = ConcurrentHashMap.newKeySet();
    private final Object runLock = new Object();
    private volatile boolean closed;
    private long nextCleanupAt;
    private boolean recovered;

    public GroupActivityService(ActivityStore store, ActivityPolicyService policies,
                                ActivityDirectory directory, FrameworkServices framework) {
        this(store, policies, directory, framework, Clock.systemUTC());
    }

    GroupActivityService(ActivityStore store, ActivityPolicyService policies, ActivityDirectory directory,
                         FrameworkServices framework, Clock clock) {
        this.store = store; this.policies = policies; this.directory = directory; this.framework = framework; this.clock = clock;
    }

    public void start() { timer.scheduleWithFixedDelay(this::tick, 5, 30, TimeUnit.SECONDS); }

    public synchronized void handle(PluginEvent event) {
        if (closed || !supportedGroupMessage(event) || blank(event.userId()) || event.userId().equals(event.selfId())) return;
        ActivityPolicy policy = policies.resolve(event.connectionId(), event.channelId());
        if (!policy.enabled()) return;
        // 即使是白名单模式也保留群成员的最小时间记录，切换模式不丢失已观察到的发言。
        String id = ActivityStore.key(event.connectionId(), event.channelId(), event.userId());
        var previous = store.find(ActivityStore.MEMBERS, id, ActivityMemberState.class).orElse(null);
        long now = clock.millis();
        String nickname = eventNickname(event);
        if (nickname.isBlank()) nickname = previous == null ? event.userId() : previous.nickname();
        store.save(ActivityStore.MEMBERS, id, new ActivityMemberState(id, ActivityStore.key(event.connectionId(), event.channelId()),
                event.connectionId(), event.channelId(), event.userId(), nickname, previous == null ? "" : previous.alias(), true,
                previous == null ? now : previous.firstObservedAt(), Math.max(now, previous == null ? 0 : previous.lastSeenAt()), "MESSAGE"));
    }

    public ActivityGroupState synchronize(String connectionId, String channelId) {
        if (closed) throw new IllegalStateException("活跃度监测已停止");
        String key = ActivityStore.key(connectionId, channelId);
        if (!syncing.add(key)) throw new IllegalArgumentException("该群正在同步成员，请稍后重试");
        try {
            var roster = directory.members(connectionId, channelId);
            long now = clock.millis();
            synchronized (this) {
                if (closed) throw new IllegalStateException("活跃度监测已停止");
                Set<String> present = new HashSet<>();
                for (var member : roster.members()) {
                    present.add(member.userId());
                    String id = ActivityStore.key(connectionId, channelId, member.userId());
                    var old = store.find(ActivityStore.MEMBERS, id, ActivityMemberState.class).orElse(null);
                    long platformSeen = member.lastSeenAt() > now ? 0 : member.lastSeenAt();
                    long lastSeen = Math.max(platformSeen, old == null ? 0 : old.lastSeenAt());
                    store.save(ActivityStore.MEMBERS, id, new ActivityMemberState(id, key, connectionId, channelId, member.userId(),
                            member.nickname(), old == null ? "" : old.alias(), true, old == null ? now : old.firstObservedAt(), lastSeen,
                            platformSeen > (old == null ? 0 : old.lastSeenAt()) ? "PLATFORM" : old == null ? "" : old.lastSeenSource()));
                }
                for (var old : members(connectionId, channelId)) {
                    if (roster.complete() && old.present() && !present.contains(old.userId())) store.save(ActivityStore.MEMBERS, old.id(),
                            new ActivityMemberState(old.id(), key, connectionId, channelId, old.userId(), old.nickname(), old.alias(),
                                    false, old.firstObservedAt(), old.lastSeenAt(), old.lastSeenSource()));
                }
                var state = new ActivityGroupState(key, connectionId, channelId, now,
                        now + (roster.complete() ? DAY : SYNC_RETRY), "", roster.warning());
                store.save(ActivityStore.GROUPS, key, state);
                return state;
            }
        } catch (Exception exception) {
            if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
            if (!closed) {
                var old = groupState(connectionId, channelId);
                store.save(ActivityStore.GROUPS, key, new ActivityGroupState(key, connectionId, channelId, old.syncedAt(),
                        clock.millis() + SYNC_RETRY, "成员同步失败（" + failureType(exception) + "）", old.rosterWarning()));
            }
            throw new IllegalStateException("群成员同步失败，请检查 QQ 连接和群访问能力", exception);
        } finally { syncing.remove(key); }
    }

    public Map<String, Object> page(String connectionId, String channelId, String keyword, String status, int page, int size) {
        var policy = policies.resolve(connectionId, channelId);
        var views = snapshot(policy);
        long inactive = views.stream().filter(row -> row.status().equals("INACTIVE")).count();
        long unobserved = views.stream().filter(row -> row.status().equals("UNOBSERVED")).count();
        String search = keyword == null ? "" : keyword.trim().toLowerCase(java.util.Locale.ROOT);
        var rows = views.stream().filter(row -> blank(status) || row.status().equals(status))
                .filter(row -> search.isEmpty() || row.id().contains(search) || row.nickname().toLowerCase(java.util.Locale.ROOT).contains(search)).toList();
        var state = groupState(connectionId, channelId);
        return Map.of("records", slice(rows, page, size), "total", rows.size(),
                "summary", Map.of("total", views.size(), "inactive", inactive, "unobserved", unobserved,
                        "active", views.size() - inactive - unobserved),
                "syncedAt", iso(state.syncedAt()), "syncError", state.syncError(), "enabled", policy.enabled(),
                "rosterWarning", state.rosterWarning() == null ? "" : state.rosterWarning());
    }

    public Map<String, Object> options(String connectionId, String channelId, String keyword, int page, int size) {
        var values = blank(channelId) ? store.byField(ActivityStore.MEMBERS, "connectionId", connectionId, ActivityMemberState.class)
                : members(connectionId, channelId);
        Map<String, Map<String, String>> unique = new LinkedHashMap<>();
        String search = keyword == null ? "" : keyword.trim().toLowerCase(java.util.Locale.ROOT);
        for (var member : values) {
            String name = blank(member.alias()) ? member.nickname() : member.alias();
            if (member.present() && (search.isEmpty() || member.userId().contains(search) || name.toLowerCase(java.util.Locale.ROOT).contains(search)))
                unique.put(member.userId(), Map.of("id", member.userId(), "name", name));
        }
        return Map.of("records", slice(new ArrayList<>(unique.values()), page, size), "total", unique.size());
    }

    public void requireKnownMembers(ActivityPolicy policy) {
        var known = blank(policy.channelId()) ? store.byField(ActivityStore.MEMBERS, "connectionId", policy.connectionId(), ActivityMemberState.class)
                : members(policy.connectionId(), policy.channelId());
        Set<String> ids = new HashSet<>(policies.resolve(policy.connectionId(), blank(policy.channelId()) ? "" : policy.channelId()).whitelistUserIds());
        for (var member : known) if (member.present()) ids.add(member.userId());
        if (!ids.containsAll(policy.whitelistUserIds())) throw new IllegalArgumentException("请从已同步的成员候选中选择白名单");
    }

    public Map<String, String> memberLabels(ActivityPolicy policy) {
        var values = blank(policy.channelId()) ? store.byField(ActivityStore.MEMBERS, "connectionId", policy.connectionId(), ActivityMemberState.class)
                : members(policy.connectionId(), policy.channelId());
        Map<String, String> labels = new LinkedHashMap<>();
        for (var member : values) if (policy.whitelistUserIds().contains(member.userId()))
            labels.put(member.userId(), (blank(member.alias()) ? member.nickname() : member.alias()) + "（" + member.userId() + "）");
        return labels;
    }

    public synchronized void alias(String connectionId, String channelId, String userId, String alias) {
        requireOpen();
        if (alias == null || alias.length() > 80) throw new IllegalArgumentException("成员备注最多 80 个字符");
        String id = ActivityStore.key(connectionId, channelId, userId);
        var old = store.find(ActivityStore.MEMBERS, id, ActivityMemberState.class)
                .orElseThrow(() -> new IllegalArgumentException("该群尚未记录此成员，请先同步成员"));
        store.save(ActivityStore.MEMBERS, id, new ActivityMemberState(id, old.groupKey(), connectionId, channelId, userId,
                old.nickname(), ActivityDirectory.clean(alias), old.present(), old.firstObservedAt(), old.lastSeenAt(), old.lastSeenSource()));
    }

    public synchronized int clear(String connectionId, String channelId) {
        requireOpen();
        var values = members(connectionId, channelId);
        for (var value : values) store.delete(ActivityStore.MEMBERS, value.id());
        String key = ActivityStore.key(connectionId, channelId);
        store.delete(ActivityStore.GROUPS, key);
        return values.size();
    }

    public Map<String, Object> runs(String connectionId, String channelId, int page, int size) {
        var rows = store.byField(ActivityStore.RUNS, "groupKey", ActivityStore.key(connectionId, channelId), ActivityRun.class)
                .stream().sorted(Comparator.comparingLong(ActivityRun::createdAt).reversed()).toList();
        return Map.of("records", slice(rows, page, size), "total", rows.size());
    }

    public ActivityRun broadcast(String connectionId, String channelId) {
        var policy = policies.resolve(connectionId, channelId);
        if (!policy.enabled()) throw new IllegalArgumentException("请先启用该群的活跃度监测");
        if (closed) throw new IllegalStateException("活跃度监测已停止");
        long now = clock.millis();
        String id = UUID.randomUUID().toString();
        var queued = new ActivityRun(id, ActivityStore.key(connectionId, channelId), connectionId, channelId, "MANUAL",
                clock.instant().atZone(ZoneId.of(policy.timeZone())).toLocalDate().toString(), policy.pushTime(), policy.timeZone(),
                "QUEUED", 0, now, now, 0, 0, "", List.of());
        store.save(ActivityStore.RUNS, id, queued);
        ownedRuns.add(id);
        timer.execute(() -> {
            try { inspect(policies.resolve(connectionId, channelId), "MANUAL", id); }
            catch (RuntimeException exception) { LOG.warning("[QQ 群自动化] 手动活跃度播报失败（" + failureType(exception) + "）"); }
        });
        return queued;
    }

    public void reset(String connectionId, String channelId) {
        requireOpen();
        var policy = policies.resolve(connectionId, channelId);
        synchronized (runLock) {
            String id = scheduledId(policy);
            var old = store.find(ActivityStore.RUNS, id, ActivityRun.class).orElse(null);
            if (old != null && List.of("CHECKING", "SENDING").contains(old.status()) && clock.millis() - old.updatedAt() < 120_000)
                throw new IllegalArgumentException("本群正在执行检测，请完成后再重置");
            // 保留旧播报审计；新的同日执行仍使用相同的确定性调度键。
            if (old != null) store.save(ActivityStore.RUNS, ActivityStore.key(id, UUID.randomUUID().toString()), old);
            store.delete(ActivityStore.RUNS, id);
        }
    }

    void tick() {
        if (closed) return;
        try {
            if (!recovered) { recoverInterrupted(); recovered = true; }
            for (ActivityPolicy policy : targets()) {
                if (closed) return;
                try {
                    var group = groupState(policy.connectionId(), policy.channelId());
                    if (clock.millis() >= group.nextSyncAt()) synchronize(policy.connectionId(), policy.channelId());
                    var now = clock.instant().atZone(ZoneId.of(policy.timeZone()));
                    if (!now.toLocalTime().isBefore(LocalTime.parse(policy.pushTime()))) inspect(policy, "SCHEDULED", scheduledId(policy));
                } catch (RuntimeException exception) {
                    LOG.warning("[QQ 群自动化] 活跃度任务失败（" + failureType(exception) + "）");
                }
            }
            if (clock.millis() >= nextCleanupAt) { cleanup(); nextCleanupAt = clock.millis() + DAY; }
        } catch (RuntimeException exception) {
            LOG.warning("[QQ 群自动化] 活跃度调度失败（" + failureType(exception) + "）");
        }
    }

    private void recoverInterrupted() {
        for (var run : store.all(ActivityStore.RUNS, ActivityRun.class)) {
            if (ownedRuns.contains(run.id())) continue;
            if (run.status().equals("SENDING")) store.save(ActivityStore.RUNS, run.id(),
                    run.state("UNKNOWN", clock.millis(), 0, run.inactiveCount(), "上次发送中断，请先确认群内消息", run.messageIds()));
            else if (List.of("QUEUED", "CHECKING").contains(run.status())) store.save(ActivityStore.RUNS, run.id(),
                    run.state("FAILED", clock.millis(), clock.millis(), 0, "上次检测中断，尚未进入发送阶段", List.of()));
        }
    }

    private List<ActivityPolicy> targets() {
        Map<String, Set<String>> groups = new LinkedHashMap<>();
        for (var setting : policies.configured()) {
            if (blank(setting.channelId()) && setting.policy().enabled()) {
                try {
                    for (var group : directory.groups(setting.connectionId()))
                        groups.computeIfAbsent(setting.connectionId(), ignored -> new HashSet<>()).add(group.id());
                } catch (RuntimeException exception) { LOG.warning("[QQ 群自动化] 活跃度连接暂不可用"); }
            } else if (!blank(setting.channelId())) {
                groups.computeIfAbsent(setting.connectionId(), ignored -> new HashSet<>()).add(setting.channelId());
            }
        }
        List<ActivityPolicy> result = new ArrayList<>();
        groups.forEach((connection, ids) -> ids.forEach(group -> {
            var policy = policies.resolve(connection, group);
            if (policy.enabled()) result.add(policy);
        }));
        return result;
    }

    private ActivityRun inspect(ActivityPolicy policy, String trigger, String id) {
        ActivityRun run;
        boolean deliveryConfirmed = false;
        synchronized (runLock) {
            if (closed) throw new IllegalStateException("活跃度监测已停止");
            var old = store.find(ActivityStore.RUNS, id, ActivityRun.class).orElse(null);
            if (old != null) {
                if (List.of("CHECKING", "SENDING").contains(old.status())) {
                    if (clock.millis() - old.updatedAt() > 120_000) {
                        old = old.state("UNKNOWN", clock.millis(), 0, old.inactiveCount(), "上次执行中断，请确认群内消息后手动重置", old.messageIds());
                        store.save(ActivityStore.RUNS, id, old);
                    }
                    return old;
                }
                if (!old.status().equals("QUEUED") && (!old.status().equals("FAILED") || old.attempts() >= MAX_ATTEMPTS || clock.millis() < old.nextRetryAt())) return old;
            }
            long now = clock.millis();
            run = new ActivityRun(id, ActivityStore.key(policy.connectionId(), policy.channelId()), policy.connectionId(), policy.channelId(), trigger,
                    clock.instant().atZone(ZoneId.of(policy.timeZone())).toLocalDate().toString(), policy.pushTime(), policy.timeZone(), "CHECKING",
                    old == null ? 1 : old.attempts() + 1, old == null ? now : old.createdAt(), now, 0, 0, "", List.of());
            store.save(ActivityStore.RUNS, id, run);
            ownedRuns.add(id);
        }
        try {
            if (!policy.enabled()) return saveRun(run.state("EMPTY", clock.millis(), 0, 0, "监测已关闭，取消本次播报", List.of()));
            var state = groupState(policy.connectionId(), policy.channelId());
            if (state.syncedAt() == 0 || clock.millis() - state.syncedAt() >= DAY) synchronize(policy.connectionId(), policy.channelId());
            var inactive = snapshot(policy).stream().filter(row -> row.status().equals("INACTIVE")).toList();
            if (inactive.isEmpty()) return saveRun(run.state("EMPTY", clock.millis(), 0, 0, "没有达到阈值的成员，无需播报", List.of()));
            if (closed) return run;
            if (!policies.resolve(policy.connectionId(), policy.channelId()).enabled())
                return saveRun(run.state("EMPTY", clock.millis(), 0, 0, "监测已关闭，取消本次播报", List.of()));
            run = run.state("SENDING", clock.millis(), 0, inactive.size(), "", List.of());
            store.save(ActivityStore.RUNS, id, run);
            var content = new PluginMessageContent(PluginMessageContent.Type.TEXT, alertText(policy, inactive), List.of(), Map.of("message_scene", "group"));
            var future = framework.messaging().sendToChannel(policy.connectionId(), policy.channelId(), content).toCompletableFuture();
            pending.add(future);
            if (closed) future.cancel(true);
            try {
                var result = future.get(20, TimeUnit.SECONDS);
                if (result == null || result.degraded() || result.messageIds() == null || result.messageIds().isEmpty())
                    throw new IllegalStateException("消息通道未确认交付");
                deliveryConfirmed = true;
                return saveRun(run.state("SENT", clock.millis(), 0, inactive.size(), "", result.messageIds()));
            } finally {
                if (!future.isDone()) future.cancel(true);
                pending.remove(future);
            }
        } catch (Exception exception) {
            Throwable root = exception;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            boolean uncertain = run.status().equals("SENDING") && (deliveryConfirmed || root instanceof TimeoutException
                    || root instanceof InterruptedException || root instanceof CancellationException);
            if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
            String error = uncertain ? "发送结果待确认，请先检查群内消息，再决定是否重置" : "检测或发送失败（" + failureType(exception) + "）"
                    + (directory.official(policy.connectionId()) ? "；官方 QQ 请检查接口权限、主动推送设置与消息频控" : "");
            return saveRun(run.state(uncertain ? "UNKNOWN" : "FAILED", clock.millis(), clock.millis() + 60_000L * run.attempts(),
                    run.inactiveCount(), error, List.of()));
        } finally { ownedRuns.remove(id); }
    }

    private ActivityRun saveRun(ActivityRun run) {
        if (!closed) store.save(ActivityStore.RUNS, run.id(), run);
        return run;
    }

    private String scheduledId(ActivityPolicy policy) {
        return ActivityStore.key(policy.connectionId(), policy.channelId(), clock.instant().atZone(ZoneId.of(policy.timeZone())).toLocalDate().toString(),
                policy.pushTime(), policy.timeZone());
    }

    private List<MemberView> snapshot(ActivityPolicy policy) {
        long now = clock.millis();
        Set<String> whitelist = new HashSet<>(policy.whitelistUserIds());
        return members(policy.connectionId(), policy.channelId()).stream().filter(ActivityMemberState::present)
                .filter(member -> !policy.whitelistMode() || whitelist.contains(member.userId())).map(member -> {
                    long baseline = member.lastSeenAt() > 0 ? member.lastSeenAt() : member.firstObservedAt();
                    double days = Math.max(0, (now - baseline) / (double) DAY);
                    String status = days >= policy.timeoutDays() ? "INACTIVE" : member.lastSeenAt() == 0 ? "UNOBSERVED" : "ACTIVE";
                    return new MemberView(member.userId(), blank(member.alias()) ? member.nickname() : member.alias(), member.alias(), status,
                            iso(member.firstObservedAt()), iso(member.lastSeenAt()), member.lastSeenSource(),
                            BigDecimal.valueOf(days).setScale(2, RoundingMode.DOWN).doubleValue(), whitelist.contains(member.userId()));
                }).sorted(Comparator.comparing((MemberView row) -> !row.status().equals("INACTIVE"))
                        .thenComparing(Comparator.comparingDouble(MemberView::silentDays).reversed()).thenComparing(MemberView::id)).toList();
    }

    private String alertText(ActivityPolicy policy, List<MemberView> inactive) {
        boolean official = directory.official(policy.connectionId());
        StringBuilder result = new StringBuilder(official
                ? "群活跃度观察提醒\n仅统计机器人实际收到的消息，不代表成员真实未发言。\n" : "群活跃度提醒\n");
        int count = 0;
        var format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of(policy.timeZone()));
        for (var member : inactive) {
            String lastSeen = member.lastSeenAt().isEmpty() ? "尚未观察到发言" : format.format(Instant.parse(member.lastSeenAt()));
            String template = official && ActivityPolicy.DEFAULT_TEMPLATE.equals(policy.alertTemplate())
                    ? "{nickname} 已连续 {days} 天未观察到发言（最后收到：{last_seen}）" : policy.alertTemplate();
            String line = template.replace("{nickname}", member.nickname())
                    .replace("{days}", BigDecimal.valueOf(member.silentDays()).stripTrailingZeros().toPlainString()).replace("{last_seen}", lastSeen);
            if (count >= 50 || result.length() + line.length() > 3300) break;
            result.append(line).append('\n'); count++;
        }
        if (count < inactive.size()) result.append("另有 ").append(inactive.size() - count).append(" 人未展示，请到后台查看完整列表。\n");
        return result.append("时区：").append(policy.timeZone()).toString();
    }

    public void queryCommand(PluginCommandContext command) {
        if (!supportedGroupMessage(command.event())) { reply(command.event(), "请在已接入 Milky 或官方 QQ 的群聊中使用此指令。"); return; }
        var event = command.event();
        var policy = policies.resolve(event.connectionId(), event.channelId());
        if (!policy.enabled()) { reply(event, "本群尚未启用活跃度监测，请由管理员在活跃度设置中开启。"); return; }
        var rows = snapshot(policy);
        boolean official = directory.official(event.connectionId());
        StringBuilder text = new StringBuilder("群活跃度概览（").append(policy.whitelistMode() ? "白名单" : official ? "已知成员" : "全员").append("）\n");
        if (official) text.append("仅统计机器人实际收到的消息，不代表成员真实未发言。\n");
        text.append("共 ").append(rows.size()).append(official ? " 人，未观察到发言 " : " 人，潜水 ").append(rows.stream().filter(row -> row.status().equals("INACTIVE")).count()).append(" 人\n");
        for (var row : rows.stream().limit(20).toList()) text.append(row.nickname()).append("：")
                .append(row.lastSeenAt().isEmpty() ? "尚未观察到发言" : (official ? "未观察到发言 " : "未发言 ") + row.silentDays() + " 天")
                .append(row.status().equals("INACTIVE") ? "（达到阈值）" : "").append('\n');
        if (rows.size() > 20) text.append("仅展示前 20 人，完整名单请到后台查看。");
        if (rows.isEmpty()) text.append("等待首次成员同步和消息采集。");
        reply(event, text.toString());
    }

    public void resetCommand(PluginCommandContext command) {
        var event = command.event();
        if (!supportedGroupMessage(event)) { reply(event, "请在已接入 Milky 或官方 QQ 的群聊中使用此指令。"); return; }
        try {
            reset(event.connectionId(), event.channelId());
            reply(event, "已重置本群今日播报状态，达到设定时间后会再次检查。");
        } catch (IllegalArgumentException exception) { reply(event, exception.getMessage()); }
    }

    private void reply(PluginEvent event, String text) {
        if (closed || event == null) return;
        try {
            var future = framework.messaging().send(new PluginMessageRequest(event.connectionId(), event.platform(), event.selfId(), event.channelId(),
                    new PluginMessageContent(PluginMessageContent.Type.TEXT, text, List.of(), event.referrer() == null ? Map.of() : event.referrer())))
                    .toCompletableFuture().orTimeout(20, TimeUnit.SECONDS);
            pending.add(future);
            if (closed) future.cancel(true);
            future.whenComplete((result, error) -> {
                pending.remove(future);
                if (error != null || result == null || result.degraded() || result.messageIds() == null || result.messageIds().isEmpty())
                    LOG.warning("[QQ 群自动化] 活跃度指令回复未交付");
            });
        } catch (RuntimeException exception) { LOG.warning("[QQ 群自动化] 活跃度指令回复失败"); }
    }

    void cleanup() {
        long now = clock.millis();
        // 仍在群的成员保留最小时间记录，避免长期潜水者因清理而消失。
        for (var member : store.all(ActivityStore.MEMBERS, ActivityMemberState.class)) {
            long cutoff = now - policies.resolve(member.connectionId(), member.channelId()).retentionDays() * DAY;
            if (!member.present() && Math.max(member.firstObservedAt(), member.lastSeenAt()) < cutoff) store.delete(ActivityStore.MEMBERS, member.id());
        }
        for (var run : store.all(ActivityStore.RUNS, ActivityRun.class)) {
            long cutoff = now - policies.resolve(run.connectionId(), run.channelId()).retentionDays() * DAY;
            if (run.createdAt() < cutoff) store.delete(ActivityStore.RUNS, run.id());
        }
    }

    private List<ActivityMemberState> members(String connectionId, String channelId) {
        return store.byField(ActivityStore.MEMBERS, "groupKey", ActivityStore.key(connectionId, channelId), ActivityMemberState.class);
    }

    private ActivityGroupState groupState(String connectionId, String channelId) {
        String key = ActivityStore.key(connectionId, channelId);
        return store.find(ActivityStore.GROUPS, key, ActivityGroupState.class)
                .orElse(new ActivityGroupState(key, connectionId, channelId, 0, 0, ""));
    }

    public static boolean isGroupMessage(PluginEvent event) {
        if (event == null || blank(event.platform()) || !Set.of("milky", "qq", "official").contains(event.platform())
                || blank(event.connectionId()) || blank(event.channelId())) return false;
        if (event.referrer() != null && "group".equals(event.referrer().get("message_scene"))) return true;
        Map<?, ?> data = nativeData(event);
        return "group".equals(data.get("message_scene"));
    }

    private boolean supportedGroupMessage(PluginEvent event) {
        if (!isGroupMessage(event)) return false;
        try { directory.connection(event.connectionId()); return true; }
        catch (IllegalArgumentException exception) { return false; }
    }

    private static Map<?, ?> nativeData(PluginEvent event) {
        if (!(event.nativeData() instanceof Map<?, ?> data)) return Map.of();
        return data.get("data") instanceof Map<?, ?> nested ? nested : data;
    }

    private static String eventNickname(PluginEvent event) {
        Map<?, ?> data = nativeData(event);
        Object value = data.get("sender");
        if (!(value instanceof Map<?, ?> sender)) value = data.get("group_member");
        if (value instanceof Map<?, ?> sender) {
            String card = ActivityDirectory.text(sender.get("card"));
            return ActivityDirectory.clean(card.isBlank() ? ActivityDirectory.text(sender.get("nickname")) : card);
        }
        String nickname = ActivityDirectory.text(data.get("sender_nickname"));
        if (nickname.isBlank() && data.get("author") instanceof Map<?, ?> author)
            nickname = ActivityDirectory.text(author.get("username"));
        return ActivityDirectory.clean(nickname);
    }

    private static String failureType(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        return cause.getClass().getSimpleName();
    }

    private static <T> List<T> slice(List<T> values, int page, int size) {
        int boundedSize = Math.clamp(size, 1, 100);
        long offset = (long) (Math.max(page, 1) - 1) * boundedSize;
        int from = (int) Math.min(values.size(), offset);
        return values.subList(from, Math.min(values.size(), from + boundedSize));
    }

    private static String iso(long time) { return time > 0 ? Instant.ofEpochMilli(time).toString() : ""; }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private void requireOpen() { if (closed) throw new IllegalStateException("活跃度监测已停止"); }

    @Override public void close() {
        closed = true;
        pending.forEach(future -> future.cancel(true)); pending.clear();
        directory.close();
        timer.shutdownNow();
        try { timer.awaitTermination(2, TimeUnit.SECONDS); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); }
    }

    public record MemberView(String id, String nickname, String alias, String status, String firstObservedAt,
                             String lastSeenAt, String lastSeenSource, double silentDays, boolean whitelisted) { }
}

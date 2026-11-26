package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.qqbotautomation.application.dto.CommunityPage;
import online.yudream.plugin.qqbotautomation.application.dto.CommunitySettings;
import online.yudream.plugin.qqbotautomation.domain.model.ReportState;

import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

/** 引用举报、人工复核与处置账本。网络结果不确定时保留记录，不自动重复处罚。 */
public class GroupReportService implements AutoCloseable {
    static final String COLLECTION = "community-report";
    private final AutomationPolicyService policies;
    private final GroupMessageArchiveService archive;
    private final PluginDocumentStore documents;
    private final GroupNotificationService notifications;
    private final GroupModerationService moderation;
    private final FrameworkServices framework;
    private final Clock clock;
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public GroupReportService(AutomationPolicyService policies, GroupMessageArchiveService archive, PluginDocumentStore documents,
                              FrameworkServices framework, GroupModerationService moderation, GroupNotificationService notifications) {
        this(policies, archive, documents, framework, moderation, notifications, Clock.systemUTC());
    }
    GroupReportService(AutomationPolicyService policies, GroupMessageArchiveService archive, PluginDocumentStore documents,
                       FrameworkServices framework, GroupModerationService moderation, GroupNotificationService notifications, Clock clock) {
        this.policies = policies; this.archive = archive; this.documents = documents; this.framework = framework;
        this.moderation = moderation; this.notifications = notifications; this.clock = clock;
    }

    public CompletableFuture<Map<String, Object>> submit(PluginEvent event, String reason) {
        Map<String, Object> incident;
        boolean created;
        synchronized (this) {
            requireRunning();
            if (!GroupMessageMetadata.isGroup(event)) throw new IllegalArgumentException("举报只能在原消息所在的群内使用");
            var policy = enabled(event.connectionId(), event.channelId());
            reason = reason(reason);
            var source = archive.source(event.connectionId(), event.channelId(), GroupMessageMetadata.replyId(event))
                    .orElseThrow(() -> new IllegalArgumentException("请回复机器人已留存的原消息再举报；原消息可能未被接收或已过期"));
            String target = source.get("senderId").toString();
            if (target.equals(event.selfId()) || target.equals(event.userId())) throw new IllegalArgumentException("不能举报机器人或自己");
            String scope = GroupMessageMetadata.scope(event.connectionId(), event.channelId());
            String id = GroupMessageMetadata.digest(scope + "\n" + source.get("messageId")).substring(0, 32);
            var existing = documents.findById(COLLECTION, id);
            incident = existing.map(LinkedHashMap::new).orElseGet(LinkedHashMap::new);
            var reporters = mapList(incident.get("reporters"));
            if (!incident.isEmpty() && (!"PENDING".equals(incident.get("status"))
                    || reporters.stream().anyMatch(m -> event.userId().equals(m.get("userId")))))
                return CompletableFuture.completedFuture(view(incident));
            String cooldownId = GroupMessageMetadata.digest(scope + "\n" + event.userId());
            long last = documents.findById("community-report-cooldown", cooldownId)
                    .map(m -> GroupMessageArchiveService.number(m, "at")).orElse(0L);
            if (clock.millis() - last < TimeUnit.SECONDS.toMillis(policy.community().reportCooldownSeconds()))
                throw new IllegalArgumentException("举报操作过于频繁，请稍后重试");
            created = incident.isEmpty();
            if (created) {
                incident.put("id", id); incident.put("scope", scope);
                incident.put("connectionId", event.connectionId()); incident.put("channelId", event.channelId());
                incident.put("messageId", source.get("messageId")); incident.put("targetId", target);
                incident.put("targetName", source.get("senderName")); incident.put("sourceContent", source.get("content"));
                incident.put("sourceReceivedAt", source.get("receivedAt")); incident.put("sourceMentions", source.get("mentions"));
                incident.put("platform", event.platform()); incident.put("selfId", event.selfId());
                incident.put("status", ReportState.PENDING.name()); incident.put("createdAt", clock.millis());
                incident.put("notification", Map.of("status", "PENDING", "deliveries", List.of()));
                incident.put("action", Map.of("status", "NONE", "message", "尚未确认"));
                incident.put("history", List.of());
            }
            reporters.add(Map.of("userId", event.userId(), "name", GroupMessageMetadata.nickname(event), "reason", reason, "at", clock.millis()));
            incident.put("reporters", reporters); incident.put("reporterCount", reporters.size()); incident.put("updatedAt", clock.millis());
            documents.save(COLLECTION, id, incident);
            documents.save("community-report-cooldown", cooldownId, Map.of("at", clock.millis()));
        }
        if (!created) return CompletableFuture.completedFuture(view(incident));
        String id = incident.get("id").toString();
        String body = "群消息举报\n编号：" + id + "\n来源群：" + event.channelId()
                + "\n被举报成员：" + incident.get("targetName") + "\n原消息：" + GroupMessageMetadata.limit(incident.get("sourceContent").toString(), 600)
                + "\n举报人：" + GroupMessageMetadata.nickname(event) + "\n原因：" + reason
                + "\n请在后台「举报处理」查看证据并处理。";
        try {
            return notifications.send(enabled(event.connectionId(), event.channelId()), event, body)
                    .handle((deliveries, error) -> {
                        synchronized (this) {
                            if (closed) throw new CancellationException("插件已停用");
                            var current = require(event.connectionId(), event.channelId(), id);
                            var sent = deliveries == null ? List.<GroupNotificationService.Delivery>of() : deliveries;
                            String status = error != null ? "FAILED" : sent.isEmpty() ? "NO_TARGET"
                                    : sent.stream().allMatch(GroupNotificationService.Delivery::success) ? "SENT"
                                    : sent.stream().anyMatch(GroupNotificationService.Delivery::success) ? "PARTIAL" : "FAILED";
                            current.put("notification", Map.of("status", status, "deliveries", sent.stream().map(GroupNotificationService.Delivery::toDocument).toList()));
                            documents.save(COLLECTION, id, current); return view(current);
                        }
                    });
        } catch (RuntimeException e) {
            synchronized (this) {
                var current = require(event.connectionId(), event.channelId(), id);
                current.put("notification", Map.of("status", "FAILED", "deliveries", List.of()));
                documents.save(COLLECTION, id, current);
                return CompletableFuture.completedFuture(view(current));
            }
        }
    }

    public CompletableFuture<Map<String, Object>> review(String connection, String group, String id, String action, String note, String operator) {
        Map<String, Object> incident;
        String actionKey = null;
        boolean kick = false;
        long seconds = 0;
        CommunitySettings actionSettings;
        synchronized (this) {
            requireRunning();
            if ("CONFIRM".equals(action)) enabled(connection, group);
            if (GroupMessageMetadata.blank(operator)) throw new IllegalArgumentException("缺少已认证的处理账号");
            note = reason(note);
            incident = require(connection, group, id);
            ReportState before = ReportState.valueOf(incident.get("status").toString()), after = before.review(action);
            if (before == after) return CompletableFuture.completedFuture(view(incident));
            var history = mapList(incident.get("history"));
            history.add(Map.of("action", action, "operatorId", operator, "note", note, "at", clock.millis()));
            incident.put("history", history); incident.put("status", after.name()); incident.put("updatedAt", clock.millis());
            documents.save(COLLECTION, id, incident);
            if (after != ReportState.CONFIRMED) return CompletableFuture.completedFuture(view(incident));
            var p = enabled(connection, group).community();
            actionSettings = p;
            long count = records(connection, group).stream().filter(m -> incident.get("targetId").equals(m.get("targetId")) && "CONFIRMED".equals(m.get("status"))).count();
            incident.put("warningCountAtReview", count);
            kick = p.warningKickThreshold() > 0 && count >= p.warningKickThreshold();
            boolean mute = p.warningMuteThreshold() > 0 && count >= p.warningMuteThreshold();
            if (!kick && !mute) {
                incident.put("action", Map.of("status", "NONE", "message", "已确认并累计警告，未达到处置阈值"));
                documents.save(COLLECTION, id, incident); return CompletableFuture.completedFuture(view(incident));
            }
            int threshold = kick ? p.warningKickThreshold() : p.warningMuteThreshold();
            actionKey = GroupMessageMetadata.digest(GroupMessageMetadata.scope(connection, group) + "\n" + incident.get("targetId") + "\n" + (kick ? "KICK" : "MUTE") + "\n" + threshold);
            if (documents.findById("community-action", actionKey).isPresent()) {
                incident.put("action", Map.of("status", "ALREADY_RECORDED", "message", "该成员的本档处置已有记录，不重复执行"));
                documents.save(COLLECTION, id, incident); return CompletableFuture.completedFuture(view(incident));
            }
            seconds = p.warningMuteSeconds();
            var plan = Map.<String, Object>of("status", "PENDING", "kind", kick ? "KICK" : "MUTE", "seconds", kick ? 0 : seconds,
                    "message", "正在检查群管理权限", "at", clock.millis());
            incident.put("action", plan);
            documents.save("community-action", actionKey, Map.of("incidentId", id, "action", plan));
            documents.save(COLLECTION, id, incident);
        }
        final String claim = actionKey;
        final boolean doKick = kick;
        final long duration = seconds;
        final long deadline = clock.millis() + 20_000;
        var snapshot = incident;
        var attempted = new java.util.concurrent.atomic.AtomicBoolean();
        CompletableFuture<?> work;
        try {
            work = moderation.requireManageable(connection, group, incident.get("targetId").toString(), incident.get("selfId").toString())
                    .thenCompose(ignored -> {
                        if (closed || clock.millis() >= deadline) return CompletableFuture.failedFuture(new CancellationException("处置等待已结束"));
                        // 禁用策略或撤销先于外部动作生效时取消后续发送。
                        synchronized (this) {
                            if (!"CONFIRMED".equals(require(connection, group, id).get("status"))) return CompletableFuture.failedFuture(new CancellationException("警告已撤销"));
                            var currentPolicy = policies.resolve(connection, group);
                            var currentSettings = currentPolicy.community();
                            if (!currentPolicy.enabled() || !currentSettings.reportsEnabled()
                                    || currentSettings.warningMuteThreshold() != actionSettings.warningMuteThreshold()
                                    || currentSettings.warningKickThreshold() != actionSettings.warningKickThreshold()
                                    || currentSettings.warningMuteSeconds() != actionSettings.warningMuteSeconds())
                                return CompletableFuture.failedFuture(new CancellationException("处置策略已变更"));
                            long currentWarnings = records(connection, group).stream().filter(m -> snapshot.get("targetId").equals(m.get("targetId")) && "CONFIRMED".equals(m.get("status"))).count();
                            if (currentWarnings < (doKick ? actionSettings.warningKickThreshold() : actionSettings.warningMuteThreshold()))
                                return CompletableFuture.failedFuture(new CancellationException("有效警告已不足阈值"));
                            attempted.set(true);
                            CompletionStage<?> actionStage = doKick ? moderation.kick(connection, group, snapshot.get("targetId").toString())
                                    : moderation.mute(connection, group, snapshot.get("targetId").toString(), duration);
                            return actionStage.thenApply(value -> (Void) null);
                        }
                    }).toCompletableFuture();
        } catch (RuntimeException error) { work = CompletableFuture.failedFuture(error); }
        pending.add(work);
        final CompletableFuture<?> tracked = work;
        return work.orTimeout(20, TimeUnit.SECONDS).handle((ignored, error) -> {
            pending.remove(tracked);
            synchronized (this) {
                var current = require(connection, group, id);
                Throwable cause = error; while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
                String status = cause == null ? "SUCCEEDED" : attempted.get() || cause instanceof TimeoutException ? "UNKNOWN"
                        : cause instanceof CancellationException ? "CANCELLED" : "FAILED";
                String message = cause == null ? (doKick ? "已移出群聊" : "已禁言 " + duration + " 秒")
                        : attempted.get() ? "请求已发出，执行结果待核实；不会自动重试"
                        : cause instanceof IllegalArgumentException ? cause.getMessage()
                        : cause instanceof TimeoutException ? "接口超时，执行结果待核实；不会自动重试"
                        : cause instanceof CancellationException ? "后续处置已取消" : "处置失败，请检查机器人群管理权限和平台能力";
                var result = Map.<String, Object>of("status", status, "kind", doKick ? "KICK" : "MUTE", "seconds", doKick ? 0 : duration, "message", message, "at", clock.millis());
                current.put("action", result); documents.save(COLLECTION, id, current);
                documents.save("community-action", claim, Map.of("incidentId", id, "action", result)); return view(current);
            }
        });
    }

    public synchronized CommunityPage<Map<String, Object>> page(String connection, String group, String status, int page, int size) {
        var rows = records(connection, group).stream().filter(m -> GroupMessageMetadata.blank(status) || status.equals(m.get("status")))
                .sorted(Comparator.comparingLong((Map<String, Object> m) -> GroupMessageArchiveService.number(m, "createdAt")).reversed()).toList();
        page = Math.max(1, page); size = Math.max(1, Math.min(50, size));
        return new CommunityPage<>(rows.stream().skip((long) (page - 1) * size).limit(size).map(this::view).toList(), rows.size(), page, size);
    }
    public synchronized Map<String, Object> detail(String connection, String group, String id) { return view(require(connection, group, id)); }
    private List<Map<String, Object>> records(String connection, String group) {
        String scope = GroupMessageMetadata.scope(connection, group);
        var list = new ArrayList<Map<String, Object>>();
        for (int page = 1; ; page++) {
            var batch = documents.findByField(COLLECTION, "scope", scope, page, 200);
            list.addAll(batch); if (batch.size() < 200) return list;
        }
    }
    private Map<String, Object> require(String connection, String group, String id) {
        return documents.findById(COLLECTION, id).filter(m -> connection.equals(m.get("connectionId")) && group.equals(m.get("channelId")))
                .map(LinkedHashMap::new).orElseThrow(() -> new IllegalArgumentException("举报记录不存在"));
    }
    private online.yudream.plugin.qqbotautomation.application.dto.AutomationPolicy enabled(String connection, String group) {
        var p = policies.resolve(connection, group);
        if (!p.enabled() || !p.community().reportsEnabled()) throw new IllegalArgumentException("本群尚未开启举报功能");
        return p;
    }
    private Map<String, Object> view(Map<String, Object> source) {
        var row = new LinkedHashMap<>(source);
        if (row.get("action") instanceof Map<?, ?> action && "PENDING".equals(action.get("status"))
                && clock.millis() - GroupMessageArchiveService.number(sourceMap(action), "at") > 25_000)
            row.put("action", Map.of("status", "UNKNOWN", "message", "处置未取得最终回执，请核实群内状态；不会自动重试"));
        if (row.get("notification") instanceof Map<?, ?> notification && "PENDING".equals(notification.get("status"))
                && clock.millis() - GroupMessageArchiveService.number(source, "createdAt") > 25_000)
            row.put("notification", Map.of("status", "UNKNOWN", "deliveries", List.of()));
        row.remove("scope"); row.remove("_id"); row.remove("pluginCode"); row.remove("selfId"); row.remove("platform"); return row;
    }
    private static Map<String, Object> sourceMap(Map<?, ?> source) {
        var map = new LinkedHashMap<String, Object>(); source.forEach((key, value) -> map.put(key.toString(), value)); return map;
    }
    private static String reason(String value) {
        if (value == null || value.isBlank() || value.length() > 500) throw new IllegalArgumentException("请填写 1–500 字的原因");
        return value.strip();
    }
    private static List<Map<String, Object>> mapList(Object source) {
        var list = new ArrayList<Map<String, Object>>();
        if (source instanceof List<?> values) for (Object value : values) if (value instanceof Map<?, ?> m) {
            var row = new LinkedHashMap<String, Object>(); m.forEach((k, v) -> row.put(k.toString(), v)); list.add(row);
        }
        return list;
    }
    private void requireRunning() { if (closed) throw new IllegalStateException("插件已停用"); }
    @Override public synchronized void close() { closed = true; pending.forEach(f -> f.cancel(true)); pending.clear(); }
}

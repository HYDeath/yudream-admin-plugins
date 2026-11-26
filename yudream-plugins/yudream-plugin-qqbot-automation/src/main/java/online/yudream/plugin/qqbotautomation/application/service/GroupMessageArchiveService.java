package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.qqbotautomation.application.dto.CommunityPage;

import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

/** 插件自己的接收记录：保留期和每群 5000 条双重限制，不依赖平台历史接口。 */
public class GroupMessageArchiveService implements AutoCloseable {
    static final String COLLECTION = "community-message";
    private static final int KEEP = 5000;
    private final PluginDocumentStore documents;
    private final AutomationPolicyService policies;
    private final Clock clock;
    private final ScheduledExecutorService cleanup;
    private final Map<String, Integer> writes = new HashMap<>();
    private volatile boolean closed;
    private static final PluginLogger LOG = PluginLogger.of(GroupMessageArchiveService.class);

    public GroupMessageArchiveService(PluginDocumentStore documents, AutomationPolicyService policies) {
        this(documents, policies, Clock.systemUTC(), true);
    }
    GroupMessageArchiveService(PluginDocumentStore documents, AutomationPolicyService policies, Clock clock, boolean schedule) {
        this.documents = documents; this.policies = policies; this.clock = clock;
        cleanup = schedule ? Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("qq-community-cleanup").factory()) : null;
        if (cleanup != null) cleanup.scheduleWithFixedDelay(this::cleanupAll, 1, 10, TimeUnit.MINUTES);
    }

    public synchronized void observe(PluginEvent event) {
        if (closed || !GroupMessageMetadata.isGroup(event) || GroupMessageMetadata.blank(event.messageId())) return;
        var p = policies.resolve(event.connectionId(), event.channelId());
        if (!p.enabled() || (!p.community().reportsEnabled() && !p.community().searchEnabled())) return;
        String scope = GroupMessageMetadata.scope(event.connectionId(), event.channelId());
        String sourceKey = GroupMessageMetadata.digest(scope + "\n" + event.messageId());
        if (!documents.findByField(COLLECTION, "sourceKey", sourceKey, 1, 1).isEmpty()) return;
        long now = clock.millis();
        // SPI 的分页以文档 ID 升序排序，反向时间前缀使每群新消息始终排在前面。
        String id = scope + "-" + String.format(Locale.ROOT, "%019d", Long.MAX_VALUE - now) + "-" + sourceKey.substring(0, 16);
        var m = new LinkedHashMap<String, Object>();
        m.put("id", id); m.put("scope", scope); m.put("sourceKey", sourceKey);
        m.put("connectionId", event.connectionId()); m.put("channelId", event.channelId());
        m.put("messageId", event.messageId()); m.put("senderId", event.userId());
        m.put("sequence", GroupMessageMetadata.text(GroupMessageMetadata.data(event).get("message_seq")));
        m.put("senderName", GroupMessageMetadata.nickname(event)); m.put("content", GroupMessageMetadata.content(event));
        m.put("mentions", GroupMessageMetadata.mentions(event)); m.put("replyMessageId", GroupMessageMetadata.replyId(event));
        m.put("category", GroupMessageMetadata.category(event)); m.put("recalled", false);
        m.put("receivedAt", now);
        documents.save(COLLECTION, id, m);
        boolean firstSeen = !writes.containsKey(scope);
        if (firstSeen) documents.save("community-archive-group", scope,
                Map.of("connectionId", event.connectionId(), "channelId", event.channelId()));
        int count = writes.merge(scope, 1, Integer::sum);
        if (firstSeen || count >= 100) { prune(event.connectionId(), event.channelId()); writes.put(scope, 0); }
    }

    /**
     * 撤回事件只追加标记，不删除原文：留存记录以到达时的原文为准，撤回后仍可溯源。
     * 撤回事件可能只带 message_seq，先按 messageId 精确匹配，未命中再按原消息序号回退。
     */
    public synchronized boolean observeRecall(PluginEvent event) {
        if (closed || GroupMessageMetadata.blank(event.connectionId()) || GroupMessageMetadata.blank(event.channelId())) return false;
        var data = GroupMessageMetadata.data(event);
        String messageId = GroupMessageMetadata.text(data.get("message_id"));
        String sequence = GroupMessageMetadata.text(data.get("message_seq"));
        String operator = firstNonBlank(GroupMessageMetadata.text(data.get("operator_id")),
                GroupMessageMetadata.text(data.get("user_id")), event.userId());
        String scope = GroupMessageMetadata.scope(event.connectionId(), event.channelId());
        for (var row : scoped(event.connectionId(), event.channelId())) {
            if (!scope.equals(row.get("scope"))) continue;
            boolean matched = !GroupMessageMetadata.blank(messageId) && messageId.equals(row.get("messageId"))
                    || !GroupMessageMetadata.blank(sequence) && sequence.equals(row.get("sequence"));
            if (!matched) continue;
            var updated = new LinkedHashMap<>(row);
            updated.put("recalled", true);
            updated.put("recalledAt", clock.millis());
            updated.put("recalledBy", GroupMessageMetadata.limit(operator, 100));
            documents.save(COLLECTION, row.get("id").toString(), updated);
            return true;
        }
        return false;
    }

    public synchronized Optional<Map<String, Object>> source(String connection, String group, String messageId) {
        if (GroupMessageMetadata.blank(messageId)) return Optional.empty();
        String key = GroupMessageMetadata.digest(GroupMessageMetadata.scope(connection, group) + "\n" + messageId);
        return documents.findByField(COLLECTION, "sourceKey", key, 1, 1).stream()
                .filter(m -> connection.equals(m.get("connectionId")) && group.equals(m.get("channelId")) && live(m, connection, group))
                .findFirst().map(LinkedHashMap::new);
    }

    public synchronized CommunityPage<Map<String, Object>> search(String connection, String group, String keyword,
            String sender, String mentionedUser, int page, int size) {
        return search(connection, group, keyword, sender, mentionedUser, "", "", "", page, size);
    }

    /**
     * 后台检索：关键词同时匹配正文、成员 ID、昵称与消息 ID；可按分类和撤回状态过滤。
     * category 取 text/image/link/other，recalled 为空或 ALL 时不过滤。
     */
    public synchronized CommunityPage<Map<String, Object>> search(String connection, String group, String keyword,
            String sender, String mentionedUser, String messageId, String category, String recalled, int page, int size) {
        var p = policies.resolve(connection, group);
        if (!p.enabled() || !p.community().searchEnabled()) throw new IllegalArgumentException("本群尚未开启消息搜索");
        page = Math.max(1, page); size = Math.min(50, Math.max(1, size));
        String query = GroupMessageMetadata.limit(GroupMessageMetadata.text(keyword).strip(), 200).toLowerCase(Locale.ROOT);
        String idFilter = GroupMessageMetadata.text(messageId).strip();
        String categoryFilter = GroupMessageMetadata.text(category).strip().toLowerCase(Locale.ROOT);
        String recalledFilter = GroupMessageMetadata.text(recalled).strip().toUpperCase(Locale.ROOT);
        if (!categoryFilter.isEmpty() && !Set.of("text", "image", "link", "other").contains(categoryFilter))
            throw new IllegalArgumentException("不支持的消息分类");
        if (!recalledFilter.isEmpty() && !Set.of("ALL", "TRUE", "FALSE").contains(recalledFilter))
            throw new IllegalArgumentException("不支持的撤回筛选");
        long cutoff = clock.millis() - TimeUnit.DAYS.toMillis(p.community().retentionDays());
        var rows = scoped(connection, group).stream()
                .sorted(Comparator.comparingLong((Map<String, Object> m) -> number(m, "receivedAt")).reversed()).limit(KEEP)
                .filter(m -> number(m, "receivedAt") >= cutoff)
                .filter(m -> GroupMessageMetadata.blank(sender) || sender.equals(m.get("senderId")))
                .filter(m -> GroupMessageMetadata.blank(mentionedUser) || m.get("mentions") instanceof List<?> ids && ids.contains(mentionedUser))
                .filter(m -> idFilter.isEmpty() || idFilter.equals(m.get("messageId"))
                        || GroupMessageMetadata.text(m.get("messageId")).contains(idFilter))
                .filter(m -> categoryFilter.isEmpty() || categoryFilter.equals(categoryOf(m)))
                .filter(m -> recalledFilter.isEmpty() || "ALL".equals(recalledFilter)
                        || "TRUE".equals(recalledFilter) == Boolean.TRUE.equals(m.get("recalled")))
                .filter(m -> query.isEmpty() || searchable(m).contains(query))
                .sorted(Comparator.comparingLong((Map<String, Object> m) -> number(m, "receivedAt")).reversed()).limit(KEEP).toList();
        return new CommunityPage<>(rows.stream().skip((long) (page - 1) * size).limit(size).map(this::publicRow).toList(), rows.size(), page, size);
    }

    private static String searchable(Map<String, Object> m) {
        return (GroupMessageMetadata.text(m.get("content")) + " " + GroupMessageMetadata.text(m.get("senderId"))
                + " " + GroupMessageMetadata.text(m.get("senderName")) + " " + GroupMessageMetadata.text(m.get("messageId")))
                .toLowerCase(Locale.ROOT);
    }

    /** 历史记录没有分类字段时按正文推断文本消息，避免升级后旧数据被分类筛选隐藏。 */
    private static String categoryOf(Map<String, Object> m) {
        String stored = GroupMessageMetadata.text(m.get("category"));
        return stored.isBlank() ? "text" : stored;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) if (!GroupMessageMetadata.blank(value)) return value;
        return "";
    }

    private Map<String, Object> publicRow(Map<String, Object> m) {
        var row = new LinkedHashMap<>(m); row.remove("scope"); row.remove("sourceKey"); row.remove("pluginCode"); row.remove("_id"); return row;
    }
    /** 群成员速查：ID、显示名、留存发言条数、最近发言时间与其中撤回条数，均来自本地留存。 */
    public synchronized List<Map<String, Object>> participants(String connection, String group) {
        var p = policies.resolve(connection, group);
        if (!p.enabled() || !p.community().searchEnabled()) return List.of();
        long cutoff = clock.millis() - TimeUnit.DAYS.toMillis(p.community().retentionDays());
        var users = new LinkedHashMap<String, Map<String, Object>>();
        for (var row : scoped(connection, group).stream()
                .sorted(Comparator.comparingLong((Map<String, Object> m) -> number(m, "receivedAt")).reversed()).limit(KEEP).toList()) if (number(row, "receivedAt") >= cutoff) {
            String id = row.get("senderId").toString();
            var member = users.computeIfAbsent(id, key -> {
                var value = new LinkedHashMap<String, Object>();
                value.put("id", key); value.put("name", key); value.put("messageCount", 0);
                value.put("lastSeenAt", 0L); value.put("recalledCount", 0);
                return value;
            });
            member.put("name", row.get("senderName").toString());
            member.put("messageCount", ((Number) member.get("messageCount")).intValue() + 1);
            member.put("lastSeenAt", Math.max(number(member, "lastSeenAt"), number(row, "receivedAt")));
            if (Boolean.TRUE.equals(row.get("recalled"))) member.put("recalledCount", ((Number) member.get("recalledCount")).intValue() + 1);
            if (row.get("mentions") instanceof List<?> ids) for (Object mentionedId : ids) users.computeIfAbsent(mentionedId.toString(), key -> {
                var mentioned = new LinkedHashMap<String, Object>();
                mentioned.put("id", key); mentioned.put("name", key); mentioned.put("messageCount", 0);
                mentioned.put("lastSeenAt", 0L); mentioned.put("recalledCount", 0);
                return mentioned;
            });
        }
        return users.values().stream().toList();
    }
    private boolean live(Map<String, Object> m, String connection, String group) {
        int days = policies.resolve(connection, group).community().retentionDays();
        return number(m, "receivedAt") >= clock.millis() - TimeUnit.DAYS.toMillis(days);
    }
    private List<Map<String, Object>> scoped(String connection, String group) {
        String scope = GroupMessageMetadata.scope(connection, group);
        var rows = new ArrayList<Map<String, Object>>();
        for (int page = 1; page <= 52; page++) {
            var batch = documents.findByField(COLLECTION, "scope", scope, page, 200);
            rows.addAll(batch); if (batch.size() < 200) break;
        }
        return rows;
    }
    synchronized void prune(String connection, String group) {
        var rows = scoped(connection, group);
        rows.sort(Comparator.comparingLong((Map<String, Object> m) -> number(m, "receivedAt")).reversed());
        long cutoff = clock.millis() - TimeUnit.DAYS.toMillis(policies.resolve(connection, group).community().retentionDays());
        for (int i = 0; i < rows.size(); i++) if (i >= KEEP || number(rows.get(i), "receivedAt") < cutoff)
            documents.delete(COLLECTION, rows.get(i).get("id").toString());
    }
    private void cleanupAll() {
        if (closed) return;
        try {
            for (int page = 1; !closed; page++) {
                var batch = documents.findAll("community-archive-group", page, 200);
                for (var group : batch) if (!closed) prune(group.get("connectionId").toString(), group.get("channelId").toString());
                if (batch.size() < 200) break;
            }
        } catch (RuntimeException e) { LOG.warn("群消息留存", "清理过期消息失败", e); }
    }
    static long number(Map<String, Object> m, String key) {
        Object n = m.get(key); return n instanceof Number value ? value.longValue() : Long.parseLong(Objects.toString(n, "0"));
    }
    @Override public synchronized void close() { closed = true; if (cleanup != null) cleanup.shutdownNow(); writes.clear(); }
}

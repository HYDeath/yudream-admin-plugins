package online.yudream.plugin.qqbotautomation.infrastructure.activity;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingConnection;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingGroup;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** QQ 连接目录：通过已发布 SPI 适配 Milky 与官方协议，完整名册与观察缓存分别处理。 */
public final class ActivityDirectory implements AutoCloseable {
    private final FrameworkServices framework;
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public ActivityDirectory(FrameworkServices framework) { this.framework = framework; }

    public List<PluginMessagingConnection> connections() {
        return framework.messaging().connections().stream()
                .filter(item -> Set.of("milky", "official").contains(text(item.protocol()))).toList();
    }

    public PluginMessagingConnection connection(String connectionId) {
        return connections().stream().filter(item -> item.id().equals(connectionId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("请选择有效的 Milky 或官方 QQ 连接"));
    }

    public boolean official(String connectionId) {
        return connections().stream().anyMatch(item -> item.id().equals(connectionId) && "official".equals(item.protocol()));
    }

    public List<PluginMessagingGroup> groups(String connectionId) {
        connection(connectionId);
        return framework.messaging().groups(connectionId);
    }

    public void requireGroup(String connectionId, String channelId) {
        if (channelId == null || channelId.isBlank() || groups(connectionId).stream().noneMatch(group -> channelId.equals(group.id())))
            throw new IllegalArgumentException("请选择该连接下有效的群聊");
    }

    public Roster members(String connectionId, String channelId) throws Exception {
        if (closed) throw new IllegalStateException("成员同步已停止");
        var connection = connection(connectionId);
        if ("official".equals(connection.protocol())) return officialMembers(connectionId, channelId, connection.userId());
        String selfId = connection.userId();
        long groupId;
        try { groupId = Long.parseLong(channelId); }
        catch (NumberFormatException exception) { throw new IllegalArgumentException("Milky 群号格式无效", exception); }
        Map<String, Object> result = invoke(connectionId, "get_group_member_list", Map.of("group_id", groupId, "no_cache", true));
        Map<?, ?> data = unwrap(result);
        if (!(data.get("members") instanceof List<?> rows))
            throw new IllegalStateException("群成员接口未返回有效的成员列表");
        List<Member> members = new ArrayList<>();
        for (Object row : rows) members.add(member(row, selfId, false));
        return new Roster(members.stream().filter(java.util.Objects::nonNull).toList(), true, "");
    }

    private Roster officialMembers(String connectionId, String channelId, String selfId) throws Exception {
        Map<String, Member> members = new LinkedHashMap<>();
        Set<String> cursors = new HashSet<>();
        String cursor = "";
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        // 官方名册需单独开通权限；直接通过 SPI 的官方原始调用分页，避免把宿主会话缓存当完整名册。
        try {
            for (int page = 0; page < 50; page++) {
                if (System.nanoTime() >= deadline) break;
                String path = "GET /v2/groups/" + encode(channelId) + "/members"
                        + (cursor.isBlank() ? "" : "?cursor=" + encode(cursor));
                Map<?, ?> data = unwrap(invoke(connectionId, path, Map.of(),
                        Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))));
                if (!(data.get("members") instanceof List<?> rows)) throw new IllegalStateException("官方成员列表格式无效");
                for (Object row : rows) {
                    Member member = member(row, selfId, true);
                    if (member != null) members.put(member.userId(), member);
                }
                // 只有明确的终止游标才证明已完整拉取；中断和缺失元数据均不能据此移除旧成员。
                if (!data.containsKey("next_cursor") || data.get("next_cursor") == null) break;
                cursor = text(data.get("next_cursor"));
                if (cursor.isBlank()) return new Roster(List.copyOf(members.values()), true, "");
                if (!cursors.add(cursor)) break;
            }
        } catch (Exception exception) {
            if (closed || exception instanceof InterruptedException) throw exception;
        }
        try {
            // 缓存补充也有独立上限，分页变慢时不再额外阻塞一个完整请求周期。
            Map<?, ?> cached = unwrap(invoke(connectionId, "get_group_member_list", Map.of("group_id", channelId), 5_000));
            if (cached.get("members") instanceof List<?> rows) for (Object row : rows) {
                Member member = member(row, selfId, true);
                if (member != null) members.putIfAbsent(member.userId(), member);
            }
        } catch (Exception exception) {
            if (closed || exception instanceof InterruptedException) throw exception;
        }
        return new Roster(List.copyOf(members.values()), false,
                "未取得完整官方群成员列表；当前仅统计已取得或收到消息的成员，保留原有成员记录。请检查官方成员接口权限或稍后重新同步。");
    }

    private Member member(Object row, String selfId, boolean official) {
        if (!(row instanceof Map<?, ?> value)) throw new IllegalStateException("群成员数据格式无效");
        String id = first(value, "user_id", "member_openid", "user_openid", "openid");
        if (id.isBlank()) throw new IllegalStateException("群成员缺少身份标识");
        if (id.equals(selfId) || official && Boolean.parseBoolean(text(value.get("bot")))) return null;
        String nickname = first(value, "card", "nickname", "username", "member_name", "name");
        long lastSeen = 0;
        if (!official) try { lastSeen = Math.multiplyExact(Long.parseLong(text(value.get("last_sent_time"))), 1000); }
        catch (NumberFormatException | ArithmeticException ignored) { }
        return new Member(id, clean(nickname.isBlank() ? id : nickname), Math.max(0, lastSeen));
    }

    private Map<String, Object> invoke(String connectionId, String method, Map<String, Object> payload) throws Exception {
        return invoke(connectionId, method, payload, 20_000);
    }

    private Map<String, Object> invoke(String connectionId, String method, Map<String, Object> payload, long timeoutMillis) throws Exception {
        if (closed) throw new IllegalStateException("成员同步已停止");
        var future = framework.messagingRaw().invoke(connectionId, method, payload).toCompletableFuture();
        pending.add(future);
        try {
            if (closed) future.cancel(true);
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } finally {
            if (!future.isDone()) future.cancel(true);
            pending.remove(future);
        }
    }

    private static Map<?, ?> unwrap(Map<String, Object> result) {
        return result == null ? Map.of() : result.get("data") instanceof Map<?, ?> data ? data : result;
    }
    private static String first(Map<?, ?> value, String... keys) {
        for (String key : keys) if (!text(value.get(key)).isBlank()) return text(value.get(key));
        return "";
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    public static String text(Object value) { return value == null ? "" : String.valueOf(value); }
    public static String clean(String value) {
        String text = value == null ? "" : value.replaceAll("[\\p{Cntrl}\\r\\n]", " ").trim();
        return text.substring(0, Math.min(text.length(), 80));
    }

    public record Member(String userId, String nickname, long lastSeenAt) { }
    public record Roster(List<Member> members, boolean complete, String warning) { }

    @Override public void close() {
        closed = true;
        pending.forEach(future -> future.cancel(true));
        pending.clear();
    }
}

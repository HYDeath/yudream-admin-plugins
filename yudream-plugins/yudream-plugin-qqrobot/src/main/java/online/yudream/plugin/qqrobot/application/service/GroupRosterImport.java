package online.yudream.plugin.qqrobot.application.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingConnection;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingRawService;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;

/**
 * 一次性核对已在群内的成员：读官方群成员名单，按 union_openid 对上登录过官网的 QQ 就直接关联，成员不用说话。
 * 只在请求文档标记 pending 时跑一次；之后新进群的人由入群申请核对。只记数量与字段名，不记任何成员 ID。
 */
public final class GroupRosterImport {
    static final String COLLECTION = "qqrobot-roster-import", REQUEST = "request";
    private static final int MAX_PAGES = 200;

    private final PluginDocumentStore documents;
    private final Supplier<List<String>> groups;
    private final Supplier<List<PluginMessagingConnection>> connections;
    private final PluginMessagingRawService raw;
    private final QqLinkService links;
    private final long pageDelay;
    private ScheduledExecutorService timer;

    public GroupRosterImport(PluginDocumentStore documents, Supplier<List<String>> groups, Supplier<List<PluginMessagingConnection>> connections,
                             PluginMessagingRawService raw, QqLinkService links) {
        this(documents, groups, connections, raw, links, 1_100); // 官方限每分钟 60 次
    }

    GroupRosterImport(PluginDocumentStore documents, Supplier<List<String>> groups, Supplier<List<PluginMessagingConnection>> connections,
                      PluginMessagingRawService raw, QqLinkService links, long pageDelay) {
        this.documents = documents;
        this.groups = groups;
        this.connections = connections;
        this.raw = raw;
        this.links = links;
        this.pageDelay = pageDelay;
    }

    public synchronized void start() {
        if (timer != null) return;
        timer = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "qqrobot-roster-import");
            thread.setDaemon(true);
            return thread;
        });
        timer.scheduleWithFixedDelay(() -> {
            try {
                runIfRequested();
            } catch (RuntimeException | LinkageError error) {
                System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "群成员核对失败: {0}", error.getClass().getSimpleName());
            }
        }, 20, 60, TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        if (timer != null) timer.shutdownNow();
        timer = null;
    }

    void runIfRequested() {
        var request = documents.findById(COLLECTION, REQUEST).orElse(Map.of());
        if (!Boolean.TRUE.equals(request.get("pending"))) return;
        var done = new LinkedHashMap<>(request);
        done.put("pending", false); // 先清标记：失败也不反复请求，由管理员再次发起
        documents.save(COLLECTION, REQUEST, done);
        String appId = String.valueOf(request.getOrDefault("appId", ""));
        List<Map<String, Object>> results = new ArrayList<>();
        for (String group : groups.get()) for (var connection : connections.get()) {
            if ("official".equals(connection.protocol()) && group != null && !group.matches("[0-9]{1,15}")) results.add(scan(connection.id(), group, appId));
        }
        done.put("finishedAt", System.currentTimeMillis());
        done.put("results", results);
        documents.save(COLLECTION, REQUEST, done);
    }

    private Map<String, Object> scan(String connection, String group, String appId) {
        int members = 0, withUnion = 0, known = 0, linked = 0;
        boolean complete = false;
        String cursor = "", error = "";
        var fields = new TreeSet<String>();
        var seen = new HashSet<String>();
        try {
            for (int page = 0; page < MAX_PAGES && !complete; page++) {
                if (page > 0) Thread.sleep(pageDelay);
                Map<?, ?> data = raw.invoke(connection, "GET /v2/groups/" + encode(group) + "/members"
                        + (cursor.isBlank() ? "" : "?cursor=" + encode(cursor)), Map.of()).toCompletableFuture().get(20, TimeUnit.SECONDS);
                if (data != null && data.get("data") instanceof Map<?, ?> nested) data = nested;
                if (data == null || !(data.get("members") instanceof List<?> rows)) {
                    error = "没有返回成员名单" + (data == null ? "" : "（" + data.get("code") + " " + data.get("message") + "）");
                    break;
                }
                for (Object row : rows) {
                    if (!(row instanceof Map<?, ?> member) || Boolean.parseBoolean(text(member.get("bot")))) continue;
                    member.keySet().forEach(key -> fields.add(String.valueOf(key)));
                    String id = text(member.get("member_openid")), union = text(member.get("union_openid"));
                    if (id.isBlank()) continue;
                    members++;
                    if (union.isBlank()) continue;
                    withUnion++;
                    if (links.unionOwner(union).isEmpty()) continue;
                    known++;
                    if (links.recognize(new PluginMessagingIdentity("official", "member_openid", id, appId, group, connection),
                            text(member.get("username")), union, System.currentTimeMillis())) linked++;
                }
                cursor = text(data.get("next_cursor"));
                complete = cursor.isBlank();
                if (!complete && !seen.add(cursor)) { error = "分页游标重复"; break; }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            error = "已中断";
        } catch (Exception failed) {
            Throwable cause = failed.getCause() == null ? failed : failed.getCause();
            String message = text(cause.getMessage()).replaceAll("[0-9A-Fa-f]{32}", "<id>");
            error = cause.getClass().getSimpleName() + ": " + message.substring(0, Math.min(300, message.length()));
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("group", group);
        result.put("complete", complete);
        result.put("members", members);
        result.put("withUnion", withUnion);
        result.put("knownLogin", known);
        result.put("linked", linked);
        result.put("fields", List.copyOf(fields));
        result.put("error", error);
        return result;
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value).trim(); }
}

package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.qqbotautomation.application.dto.ActivityPolicy;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityStore;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityDirectory;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import java.util.function.Function;

public final class ActivityTestSupport implements AutoCloseable {
    public final MemoryDocuments documents = new MemoryDocuments();
    public final MutableClock clock = new MutableClock(Instant.parse("2026-11-02T14:00:00Z"));
    public final List<PluginMessageRequest> sent = new ArrayList<>();
    public final Map<String, List<Map<String, Object>>> rosters = new LinkedHashMap<>();
    public int rosterCalls;
    public final List<String> officialCalls = new ArrayList<>();
    public Function<String, CompletionStage<Map<String, Object>>> officialApi = method ->
            CompletableFuture.failedFuture(new IllegalStateException("Official member permission unavailable"));
    public Supplier<CompletionStage<PluginMessageResult>> delivery = () -> CompletableFuture.completedFuture(new PluginMessageResult(List.of("m-1"), true, false));
    public final FrameworkServices framework;
    public final ActivityStore store = new ActivityStore(documents);
    public final ActivityPolicyService policies = new ActivityPolicyService(store);
    public ActivityDirectory directory;
    public GroupActivityService service;

    public ActivityTestSupport() {
        var messaging = proxy(PluginMessagingService.class, (method, args) -> switch (method) {
            case "connections" -> List.of(new PluginMessagingConnection("a", "机器人 A", "milky", "999", "milky"),
                    new PluginMessagingConnection("b", "机器人 B", "milky", "998", "milky"),
                    new PluginMessagingConnection("official", "官方", "qq", "997", "official"),
                    new PluginMessagingConnection("other", "其他平台", "other", "996", "other"));
            case "groups" -> List.of(new PluginMessagingGroup("100", "一群"), new PluginMessagingGroup("200", "二群"));
            case "sendToChannel" -> {
                sent.add(new PluginMessageRequest((String) args[0], "milky", "999", (String) args[1], (PluginMessageContent) args[2]));
                yield delivery.get();
            }
            case "send" -> { sent.add((PluginMessageRequest) args[0]); yield delivery.get(); }
            default -> null;
        });
        var raw = proxy(PluginMessagingRawService.class, (method, args) -> {
            rosterCalls++;
            Map<?, ?> payload = (Map<?, ?>) args[2];
            if ("official".equals(args[0])) {
                String methodName = (String) args[1];
                officialCalls.add(methodName);
                if (methodName.startsWith("GET /v2/")) return officialApi.apply(methodName);
                if (!(payload.get("group_id") instanceof String)) throw new AssertionError("Official group_id must stay an OpenID string");
                return CompletableFuture.completedFuture(Map.of("members", rosters.getOrDefault(args[0] + ":" + payload.get("group_id"), List.of()), "cached", true));
            }
            if (!(payload.get("group_id") instanceof Long)) throw new AssertionError("Milky group_id must be int64");
            return CompletableFuture.completedFuture(Map.of("members", rosters.getOrDefault(args[0] + ":" + payload.get("group_id"), List.of())));
        });
        framework = proxy(FrameworkServices.class, (method, args) -> switch (method) {
            case "messaging" -> messaging;
            case "messagingRaw" -> raw;
            default -> null;
        });
        directory = new ActivityDirectory(framework);
        service = new GroupActivityService(store, policies, directory, framework, clock);
    }

    public ActivityPolicy policy(String connection, String group, boolean enabled, boolean whitelist, List<String> ids, String time, String zone) {
        return new ActivityPolicy(connection, group, enabled, whitelist, ids, time, zone, 1, 90, ActivityPolicy.DEFAULT_TEMPLATE);
    }

    public void enable(String connection, String group) { policies.save(policy(connection, group, true, false, List.of(), "09:00", "UTC")); }

    public void roster(String connection, String group, String id, long lastSeenMillis) {
        rosters.put(connection + ":" + group, List.of(Map.of("user_id", Long.parseLong(id), "nickname", "成员" + id,
                "card", "", "last_sent_time", lastSeenMillis / 1000)));
    }

    public static PluginEvent event(String connection, String group, String user, String scene) {
        return new PluginEvent("", "message_receive", "milky", user, group, "", null, null,
                Map.of("message_scene", scene), "message_receive", Map.of("sender", Map.of("nickname", "昵称" + user)), connection, "999", "m-event");
    }

    public GroupActivityService restart() {
        service.close();
        directory = new ActivityDirectory(framework);
        service = new GroupActivityService(store, new ActivityPolicyService(store), directory, framework, clock);
        return service;
    }

    @Override public void close() { service.close(); }

    public static final class MutableClock extends Clock {
        private Instant now;
        MutableClock(Instant now) { this.now = now; }
        public void advance(long millis) { now = now.plusMillis(millis); }
        public void at(String instant) { now = Instant.parse(instant); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    public static final class MemoryDocuments implements PluginDocumentStore {
        private final Map<String, Map<String, Object>> values = new LinkedHashMap<>();
        public boolean failSentOnce;
        @Override public synchronized Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            if (failSentOnce && "SENT".equals(document.get("status"))) { failSentOnce = false; throw new IllegalStateException("database unavailable"); }
            var value = new LinkedHashMap<>(document);
            values.put(collection + ":" + id, value);
            return value;
        }
        @Override public synchronized Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(values.get(collection + ":" + id)).map(LinkedHashMap::new);
        }
        @Override public synchronized List<Map<String, Object>> findAll(String collection, int page, int size) { return select(collection, null, null, page, size); }
        @Override public synchronized List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) { return select(collection, field, value, page, size); }
        private List<Map<String, Object>> select(String collection, String field, Object value, int page, int size) {
            var rows = values.entrySet().stream().filter(entry -> entry.getKey().startsWith(collection + ":"))
                    .map(Map.Entry::getValue).filter(row -> field == null || java.util.Objects.equals(row.get(field), value)).toList();
            int from = Math.min(Math.max(page - 1, 0) * size, rows.size());
            return rows.subList(from, Math.min(from + size, rows.size())).stream().<Map<String, Object>>map(LinkedHashMap::new).toList();
        }
        @Override public synchronized long count(String collection) { return values.keySet().stream().filter(key -> key.startsWith(collection + ":")).count(); }
        @Override public synchronized void delete(String collection, String id) { values.remove(collection + ":" + id); }
    }

    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, Handler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> handler.call(method.getName(), args));
    }
    private interface Handler { Object call(String method, Object[] args) throws Exception; }
}

package online.yudream.base.plugin.invitation;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.accountrisk.api.AccountRiskApi;
import online.yudream.base.plugin.invitation.bootstrap.InvitationPlugin;
import online.yudream.base.plugin.registrationprovision.api.WebsiteRoles;
import online.yudream.base.plugin.rewarddelivery.api.RewardDeliveryApi;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** 宿主替身：内存文档库（每次读写都让出线程以放大竞争）、用户、主号名、风控与奖励服务。 */
final class FakeHost {
    private static final ObjectMapper JSON = new ObjectMapper();
    final Map<String, String> risk = new ConcurrentHashMap<>();
    final List<RewardDeliveryApi.RewardEvent> rewards = new CopyOnWriteArrayList<>();
    volatile boolean rewardFails;
    private final Map<String, PluginUserProfile> users = new ConcurrentHashMap<>();
    private final Map<String, String> primaries = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Map<String, Object>>> data = new ConcurrentHashMap<>();

    record Reply(int status, Map<String, Object> body) {
        Map<String, Object> data() { return body; }
    }

    void user(long id, String name) {
        users.put(String.valueOf(id), new PluginUserProfile(id, name, name, name + "@x", "", "", "", "ACTIVE"));
    }

    void player(long id, String name) { user(id, name); primaries.put(String.valueOf(id), name); }

    void status(long id, String status) {
        users.computeIfPresent(String.valueOf(id), (k, u) -> new PluginUserProfile(u.id(), u.username(), u.nickname(), u.email(), "", "", "", status));
    }

    List<Map<String, Object>> rows(String collection) { return List.copyOf(table(collection).values()); }

    void legacy(String inviter, String invitee, long createdAt, String status) {
        String id = inviter + ":" + invitee;
        table("invitation_relations").put(id, new LinkedHashMap<>(Map.of("id", id, "inviterUserId", inviter, "inviteeUserId", invitee,
                "status", status, "playMs", 0L, "createdAt", createdAt)));
    }

    /** 把一份文档里所有时间字段往前拨，相当于过去了 millis。 */
    void age(String collection, String id, long millis) {
        table(collection).computeIfPresent(id, (k, row) -> {
            var copy = new LinkedHashMap<>(row);
            copy.replaceAll((key, value) -> value instanceof Long time && time > 1_000_000_000_000L ? (Object) (time - millis) : value);
            return copy;
        });
    }

    private Map<String, Map<String, Object>> table(String name) { return data.computeIfAbsent(name, k -> new ConcurrentHashMap<>()); }

    private final PluginDocumentStore store = new PluginDocumentStore() {
        private void yieldNow() { try { Thread.sleep(1); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
        @Override public Map<String, Object> save(String c, String id, Map<String, Object> doc) {
            yieldNow();
            var copy = new LinkedHashMap<>(doc); copy.put("id", id); table(c).put(id, copy); return new LinkedHashMap<>(copy);
        }
        @Override public Optional<Map<String, Object>> findById(String c, String id) {
            Optional<Map<String, Object>> found = Optional.ofNullable(table(c).get(id)).map(LinkedHashMap::new); yieldNow(); return found;
        }
        @Override public List<Map<String, Object>> findAll(String c, int page, int size) { return page(new TreeMap<>(table(c)).values().stream().toList(), page, size); }
        @Override public List<Map<String, Object>> findByField(String c, String f, Object v, int page, int size) {
            var found = page(new TreeMap<>(table(c)).values().stream().filter(r -> v.equals(r.get(f))).toList(), page, size); yieldNow(); return found;
        }
        private List<Map<String, Object>> page(List<Map<String, Object>> all, int page, int size) {
            return all.stream().skip((long) (page - 1) * size).limit(size).<Map<String, Object>>map(LinkedHashMap::new).toList();
        }
        @Override public long count(String c) { return table(c).size(); }
        @Override public void delete(String c, String id) { table(c).remove(id); }
    };

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }

    /** 按真实 onEnable 装配一个插件实例；再次调用等于热重载期间的第二个实例。 */
    Site start() {
        var userService = proxy(PluginUserService.class, (p, m, a) -> switch (m.getName()) {
            case "findById" -> Optional.ofNullable(users.get(String.valueOf(a[0])));
            case "findByUsername" -> users.values().stream().filter(u -> u.username().equalsIgnoreCase(String.valueOf(a[0]))).findFirst();
            default -> throw new UnsupportedOperationException(m.getName());
        });
        var framework = proxy(FrameworkServices.class, (p, m, a) -> {
            if (m.getName().equals("users")) return userService;
            throw new UnsupportedOperationException(m.getName());
        });
        var roles = proxy(WebsiteRoles.class, (p, m, a) -> {
            if (m.getName().equals("primaryName")) return primaries.getOrDefault(String.valueOf(a[0]), "");
            throw new UnsupportedOperationException(m.getName());
        });
        var riskApi = proxy(AccountRiskApi.class, (p, m, a) ->
                new AccountRiskApi.Decision(String.valueOf(a[0]), risk.getOrDefault(String.valueOf(a[0]), "OK"), 0, List.of(), 0));
        RewardDeliveryApi rewardApi = event -> {
            if (rewardFails) throw new IllegalStateException("奖励服务不可用");
            rewards.add(event); // 故意不去重：邀请插件自身就不能重复提交
            return Map.of();
        };
        var controllers = new ArrayList<Object>();
        var context = proxy(PluginContext.class, (p, m, a) -> switch (m.getName()) {
            case "documents" -> store;
            case "framework" -> framework;
            case "dependencyAvailable" -> true;
            case "registerHttpController" -> { controllers.add(a[0]); yield null; }
            case "exposeService" -> null;
            case "service" -> a[1] == WebsiteRoles.class ? Optional.of(roles) : a[1] == AccountRiskApi.class ? Optional.of(riskApi)
                    : a[1] == RewardDeliveryApi.class ? Optional.of(rewardApi) : Optional.empty();
            default -> throw new UnsupportedOperationException(m.getName());
        });
        new InvitationPlugin().onEnable(context);
        return new Site(controllers);
    }

    record Site(List<Object> controllers) {
        Reply get(Integer user, String path) { return call("GET", user, path, Map.of(), null); }
        Reply put(Integer user, String path, String code) { return call("PUT", user, path, Map.of(), Map.of("code", code)); }
        Reply post(Integer user, String path, Object body) { return call("POST", user, path, Map.of(), body); }
        Reply lookup(Integer user, String code) { return call("GET", user, "/me/code-lookup", Map.of("code", List.of(code)), null); }
        Reply bind(Integer user, String code) { return post(user, "/me/inviter", Map.of("code", code)); }
        Reply report(int user, long playMs) { return post(9, "/admin/report-playtime/" + user, Map.of("playMs", playMs)); }

        Reply lookupFrom(String address, Integer user, String code) {
            return call("GET", user, "/me/code-lookup", Map.of("code", List.of(code)), null, Map.of("x-real-ip", List.of(address)));
        }

        private Reply call(String method, Integer user, String path, Map<String, List<String>> query, Object body) {
            return call(method, user, path, query, body, Map.of());
        }

        @SuppressWarnings("unchecked")
        private Reply call(String method, Integer user, String path, Map<String, List<String>> query, Object body, Map<String, List<String>> headers) {
            try {
                for (Object controller : controllers) for (var m : controller.getClass().getMethods()) {
                    var endpoint = m.getAnnotation(PluginHttpEndpoint.class);
                    if (endpoint == null || !endpoint.method().equals(method) || !path.matches(endpoint.path().replaceAll("\\{[^}]+}", "[^/]+"))) continue;
                    var request = new PluginHttpRequest(method, path, headers, query, body == null ? "" : JSON.writeValueAsString(body),
                            user == null ? null : new PluginPrincipal(user.longValue(), List.of()));
                    var response = (PluginHttpResponse) m.invoke(controller, request);
                    return new Reply(response.status(), new LinkedHashMap<>((Map<String, Object>) response.body()));
                }
                return new Reply(404, Map.of("message", "没有这个接口"));
            } catch (java.lang.reflect.InvocationTargetException e) {
                return new Reply(500, Map.of("message", String.valueOf(e.getCause())));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}

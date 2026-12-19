package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * 测试用比对（默认关）：已配置群的消息、入群申请、成员进出事件里有没有 union_openid，
 * 以及它与发送者官网账号 QQ 登录时拿到的 unionid 是否一致。
 *
 * <p>只保存结果次数和原始事件里的字段名（标明有值或为空），不保存、不记录任何 ID 或内容。只用于判断能否免验证码识别，不参与任何放行。</p>
 */
public final class UnionProbeService {
    static final String COLLECTION = "qqrobot-union-probe";
    private static final String SETTINGS = "settings";
    private static final String LOGIN_API = "online.yudream.base.plugin.externalauthqq.api.QqOAuthIdentityApi";

    /** 官网账号 QQ 登录的 unionid 是否与给定值一致；没有登录记录时为空。 */
    public interface LoginUnion {
        Optional<Boolean> matches(Long userId, String unionId);
    }

    private final PluginDocumentStore documents;
    private final SettingsService settings;
    private final QqLinkService links;
    private final LoginUnion login;
    private volatile boolean enabled;

    public UnionProbeService(PluginContext context, SettingsService settings, QqLinkService links) {
        this(context.documents(), settings, links, (userId, unionId) -> {
            try {
                if (!context.dependencyAvailable("external-auth-qq")) return Optional.empty();
                Class<?> type = Class.forName(LOGIN_API, false, UnionProbeService.class.getClassLoader());
                Object provider = context.service("external-auth-qq", type).orElse(null);
                if (provider == null) return Optional.empty();
                Object result = type.getMethod("unionIdMatches", Long.class, String.class).invoke(provider, userId, unionId);
                return result instanceof Optional<?> value ? value.map(Boolean.class::cast) : Optional.empty();
            } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
                return Optional.empty();
            }
        });
    }

    UnionProbeService(PluginDocumentStore documents, SettingsService settings, QqLinkService links, LoginUnion login) {
        this.documents = documents;
        this.settings = settings;
        this.links = links;
        this.login = login;
        this.enabled = documents.findById(COLLECTION, SETTINGS).map(row -> Boolean.TRUE.equals(row.get("enabled"))).orElse(false);
    }

    public void onEvent(PluginEvent event) {
        if (!enabled || event == null || event.channelId() == null || event.userId() == null || event.userId().equals(event.selfId())
                || settings.configuredGroup(event.channelId()).filter(group -> group.enabled()).isEmpty()) return;
        try {
            record(event);
        } catch (RuntimeException error) {
            System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "unionid 比对失败: {0}", error.getClass().getSimpleName());
        }
    }

    private synchronized void record(PluginEvent event) {
        Map<?, ?> data = event.nativeData() instanceof Map<?, ?> map ? map : Map.of();
        Map<?, ?> raw = data.get("native") instanceof Map<?, ?> map ? map : data;
        String kind = text(data.get("native_type"));
        if (kind.isBlank()) kind = text(event.nativeType()).isBlank() ? event.type() : event.nativeType();
        if (!kind.matches("[A-Za-z_]{1,60}")) kind = event.type();
        String union = unionOf(event);
        String result;
        if (union.isBlank()) {
            result = "absent";
        } else {
            Map<String, Object> refs = event.referrer() == null ? Map.of() : event.referrer();
            var owner = links.owner(new PluginMessagingIdentity(text(refs.get("protocol")), text(refs.get("identityType")),
                    event.userId(), text(refs.get("appId")), event.channelId(), event.connectionId()));
            result = owner.isEmpty() ? links.unionOwner(union).isPresent() ? "knownLogin" : "notLinked" : login.matches(owner.get(), union).map(same -> same ? "match" : "noMatch").orElse("noLoginUnionId");
        }
        var row = new LinkedHashMap<>(documents.findById(COLLECTION, kind).orElse(Map.of()));
        row.put("kind", kind);
        row.put(result, QqLinkService.number(row.get(result)) + 1);
        var fields = new TreeSet<String>();
        if (row.get("fields") instanceof Collection<?> saved) saved.forEach(value -> fields.add(String.valueOf(value)));
        names("", raw, fields, 0);
        row.put("fields", new ArrayList<>(fields).subList(0, Math.min(200, fields.size())));
        row.put("lastAt", System.currentTimeMillis());
        documents.save(COLLECTION, kind, row);
    }

    /** 事件里的用户统一标识：入群申请在最外层，群消息在 author 里；没有时为空串。 */
    static String unionOf(PluginEvent event) {
        Map<?, ?> data = event.nativeData() instanceof Map<?, ?> map ? map : Map.of();
        Map<?, ?> raw = data.get("native") instanceof Map<?, ?> map ? map : data;
        String union = text(raw.get("union_openid"));
        return union.isBlank() && raw.get("author") instanceof Map<?, ?> author ? text(author.get("union_openid")) : union;
    }

    /** 由 QQ 登录插件按 unionid 查官网账号；插件缺失或版本过旧时为空，查询出错时抛异常（入群核对会重试）。 */
    public static Optional<Long> loginOwner(PluginContext context, String union) {
        try {
            if (!context.dependencyAvailable("external-auth-qq")) return Optional.empty();
            Class<?> type = Class.forName(LOGIN_API, false, UnionProbeService.class.getClassLoader());
            Object provider = context.service("external-auth-qq", type).orElse(null);
            if (provider == null) return Optional.empty();
            return type.getMethod("findUserIdByUnionId", String.class).invoke(provider, union) instanceof Optional<?> value
                    ? value.map(Long.class::cast) : Optional.empty();
        } catch (java.lang.reflect.InvocationTargetException error) {
            throw new IllegalStateException("按 unionid 查询官网账号失败", error.getCause());
        } catch (ReflectiveOperationException | LinkageError error) {
            return Optional.empty();
        }
    }

    /** 字段名，注明有值还是为空；列表只看元素里的字段名。 */
    private static void names(String prefix, Map<?, ?> map, TreeSet<String> out, int depth) {
        map.forEach((key, value) -> {
            String name = String.valueOf(key);
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]{0,40}")) return; // 以 ID 为键的映射不记
            boolean empty = value == null || value instanceof String text && text.isBlank()
                    || value instanceof Collection<?> list && list.isEmpty() || value instanceof Map<?, ?> nested && nested.isEmpty();
            out.add(prefix + name + (empty ? "（空）" : ""));
            if (depth >= 3) return;
            if (value instanceof Map<?, ?> nested) names(prefix + name + ".", nested, out, depth + 1);
            if (value instanceof List<?> list) for (Object item : list) {
                if (item instanceof Map<?, ?> nested) names(prefix + name + "[].", nested, out, depth + 1);
            }
        });
    }

    public Map<String, Object> report() {
        return Map.of("enabled", enabled, "records", documents.findAll(COLLECTION, 1, 100).stream()
                .filter(row -> row.get("kind") != null).toList());
    }

    public synchronized Map<String, Object> update(boolean enabled, boolean clear) {
        documents.save(COLLECTION, SETTINGS, Map.of("enabled", enabled));
        this.enabled = enabled;
        if (clear) for (var row : documents.findAll(COLLECTION, 1, 100)) {
            if (row.get("kind") != null) documents.delete(COLLECTION, String.valueOf(row.get("kind")));
        }
        return report();
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}

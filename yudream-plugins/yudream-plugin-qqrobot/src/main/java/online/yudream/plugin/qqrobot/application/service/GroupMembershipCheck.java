package online.yudream.plugin.qqrobot.application.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import online.yudream.base.plugin.registrationprovision.api.QqGroupMembership;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingConnection;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingRawService;

/**
 * 实时判断官网账号的 QQ 是否在任一已启用的配置群内：逐群用非官方协议连接拉取完整成员列表（no_cache）。
 * 任一群查到 → IN_GROUP；所有群都拿到了完整名册且都没有 → NOT_IN_GROUP；有群查询失败 / 无群 / 无连接 → UNKNOWN。
 * 官方协议拿不到完整名册；改为认「10 分钟内发过官网验证码」或「退群后又收到入群事件 / 发言」（{@link QqLinkService}），先于名册判定。
 */
public final class GroupMembershipCheck implements QqGroupMembership {
    private static final long TOTAL_MILLIS = 10_000;
    private final Supplier<List<String>> groupIds;
    private final Supplier<List<PluginMessagingConnection>> connections;
    private final Function<String, Set<String>> qqNumbers;
    private final PluginMessagingRawService raw;
    private final QqLinkService links;

    public GroupMembershipCheck(Supplier<List<String>> groupIds, Supplier<List<PluginMessagingConnection>> connections,
                                Function<String, Set<String>> qqNumbers, PluginMessagingRawService raw, QqLinkService links) {
        this.groupIds = groupIds;
        this.connections = connections;
        this.qqNumbers = qqNumbers;
        this.raw = raw;
        this.links = links;
    }

    @Override
    public Status status(String owner) {
        if (links != null && links.provenInGroup(Long.valueOf(owner))) return Status.IN_GROUP;
        return roster(owner);
    }

    @Override
    public Link link(String owner) {
        if (links == null) return Link.UNKNOWN;
        return links.linked(Long.valueOf(owner)) ? Link.LINKED : Link.NOT_LINKED;
    }

    private volatile GroupEntryGate gate;
    private volatile Function<Long, Map<String, String>> bound = owner -> Map.of();

    public void attachEntryGate(GroupEntryGate gate, Function<Long, Map<String, String>> bound) {
        this.gate = gate;
        this.bound = bound;
    }

    @Override
    public boolean entryRequired() {
        return gate != null && gate.required();
    }

    @Override
    public java.util.Optional<String> entryRefusal(online.yudream.base.plugin.registrationprovision.api.WebsiteAccounts.Account account) {
        if (gate == null) return java.util.Optional.empty();
        return account == null ? gate.refuseUnknownPlayer()
                : gate.refuse(Long.valueOf(account.owner()), account.standing().name(), account.knownSince());
    }

    @Override
    public Map<String, String> boundRoles(String owner) {
        return bound.apply(Long.valueOf(owner));
    }

    /** 只按群成员名册判断。 */
    Status roster(String owner) {
        Set<String> qqs = qqNumbers.apply(owner);
        if (qqs == null || qqs.isEmpty()) return Status.NOT_IN_GROUP;
        List<String> groups = groupIds.get().stream().filter(id -> id != null && id.matches("[1-9][0-9]{4,12}")).toList();
        List<PluginMessagingConnection> usable = new ArrayList<>();
        for (var connection : connections.get()) {
            if (connection != null && !"official".equalsIgnoreCase(connection.protocol())) usable.add(connection);
        }
        if (groups.isEmpty() || usable.isEmpty()) return Status.UNKNOWN;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOTAL_MILLIS);
        boolean unknown = false;
        for (String group : groups) {
            Set<String> members = null;
            for (var connection : usable) {
                long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (left <= 0) break;
                members = members(connection.id(), group, left);
                if (members != null) break;
            }
            if (members == null) {
                unknown = true;
                continue;
            }
            for (String qq : qqs) if (members.contains(qq)) return Status.IN_GROUP;
        }
        return unknown ? Status.UNKNOWN : Status.NOT_IN_GROUP;
    }

    /** 完整成员 QQ 集合；接口失败、超时或格式不符返回 null。 */
    private Set<String> members(String connectionId, String group, long timeoutMillis) {
        try {
            Map<String, Object> result = raw.invoke(connectionId, "get_group_member_list",
                    Map.of("group_id", Long.parseLong(group), "no_cache", true))
                    .toCompletableFuture().get(timeoutMillis, TimeUnit.MILLISECONDS);
            List<?> rows = rows(result);
            if (rows == null) return null;
            Set<String> ids = new LinkedHashSet<>();
            for (Object row : rows) {
                if (row instanceof Map<?, ?> member && member.get("user_id") != null) ids.add(String.valueOf(member.get("user_id")));
            }
            return ids;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception error) {
            return null;
        }
    }

    private static List<?> rows(Map<String, Object> result) {
        if (result == null) return null;
        Object status = result.get("status");
        if (status != null && !"ok".equalsIgnoreCase(String.valueOf(status))) return null;
        Object retcode = result.get("retcode");
        if (retcode != null && !"0".equals(String.valueOf(retcode))) return null;
        Object data = result.containsKey("data") ? result.get("data") : result;
        if (data instanceof List<?> list) return list;
        if (data instanceof Map<?, ?> map && map.get("members") instanceof List<?> list) return list;
        return null;
    }

    /** 官网账号的 QQ 号：账号资料 qq 字段 + 非官方协议的消息身份（纯数字）。 */
    public static Set<String> qqNumbersOf(online.yudream.base.plugin.spi.system.user.PluginUserService users, String owner) {
        Set<String> result = new LinkedHashSet<>();
        long id;
        try {
            id = Long.parseLong(owner);
        } catch (NumberFormatException error) {
            return result;
        }
        users.findById(id).map(profile -> profile.qq()).filter(qq -> qq != null && qq.matches("[1-9][0-9]{4,12}")).ifPresent(result::add);
        try {
            for (var identity : users.listMessagingIdentities(id)) {
                if (identity != null && !"official".equalsIgnoreCase(identity.protocol())
                        && identity.identity() != null && identity.identity().matches("[1-9][0-9]{4,12}")) result.add(identity.identity());
            }
        } catch (RuntimeException ignored) {
            // 资料里的 qq 字段仍可用
        }
        return result;
    }
}

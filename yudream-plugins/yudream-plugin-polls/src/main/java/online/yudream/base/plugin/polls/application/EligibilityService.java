package online.yudream.base.plugin.polls.application;

import java.util.List;
import java.util.Optional;
import online.yudream.base.plugin.polls.domain.Poll;
import online.yudream.base.plugin.polls.infrastructure.ProposalRepository;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;

/**
 * 参与资格判定。
 *
 * <p>旧系统的规则基于 MySQL 的 {@code users} / {@code user_profiles}（进服天数、最近登录）。
 * 新宿主里这些数据属于 minecraft-server 插件，投票插件<b>软依赖</b>它：
 * 装了就读玩家活动数据，没装则把「进服天数 / 最近活跃」两项要求视为满足，并在资质接口里
 * 标注 {@code activitySource=unavailable}，让前端与管理员知道当前判定依据不足。</p>
 *
 * <p>账号绑定要求（必须有系统用户）由宿主登录态保证，不再单独查旧表。</p>
 */
public final class EligibilityService {
    private static final long DAY_MILLIS = 24L * 60 * 60 * 1000;

    private final PluginContext context;
    private final ProposalRepository proposals;

    public EligibilityService(PluginContext context, ProposalRepository proposals) {
        this.context = context;
        this.proposals = proposals;
    }

    public record Decision(boolean eligible, String reason, String activitySource) {
        public static Decision ok(String activitySource) {
            return new Decision(true, "", activitySource);
        }

        public static Decision denied(String reason, String activitySource) {
            return new Decision(false, reason, activitySource);
        }
    }

    /** 投票资格：只校验进服天数与最近活跃（账号绑定由登录态保证）。 */
    public Decision evaluate(Poll poll, String userId) {
        if (poll.minServerDays() <= 0 && poll.maxInactiveDays() <= 0) {
            return Decision.ok("not-required");
        }
        Optional<OnlineWindow> window = onlineWindow(userId);
        if (window.isEmpty()) {
            return Decision.ok("unavailable");
        }
        long now = System.currentTimeMillis();
        OnlineWindow data = window.get();
        if (poll.minServerDays() > 0) {
            long required = poll.minServerDays() * DAY_MILLIS;
            if (data.firstSeenAt() <= 0 || now - data.firstSeenAt() < required) {
                return Decision.denied("需要进服满 " + poll.minServerDays() + " 天后才能参与", "minecraft-server");
            }
        }
        if (poll.maxInactiveDays() > 0) {
            long threshold = now - poll.maxInactiveDays() * DAY_MILLIS;
            if (data.lastSeenAt() <= 0 || data.lastSeenAt() < threshold) {
                return Decision.denied("需要最近 " + poll.maxInactiveDays() + " 天内登录过服务器", "minecraft-server");
            }
        }
        return Decision.ok("minecraft-server");
    }

    /** 提案资格：注册天数 + 当天登录 + 待审/生效中数量上限。 */
    public Decision evaluateProposal(String userId, SettingsService settings) {
        long now = System.currentTimeMillis();
        Optional<OnlineWindow> window = onlineWindow(userId);
        String source = window.isPresent() ? "minecraft-server" : "unavailable";

        int minDays = settings.proposalMinRegisterDays();
        if (minDays > 0) {
            if (window.isEmpty()) {
                return Decision.denied("玩家活动数据不可用，暂时无法校验注册天数（请启用 minecraft-server 插件或联系管理员）",
                        "unavailable");
            }
            OnlineWindow data = window.get();
            if (data.firstSeenAt() <= 0 || now - data.firstSeenAt() < minDays * DAY_MILLIS) {
                return Decision.denied("注册需满 " + minDays + " 天后才能发起投票", source);
            }
        }
        if (settings.proposalRequireTodayLogin()) {
            if (window.isEmpty()) {
                return Decision.denied("玩家活动数据不可用，暂时无法校验今日登录（请启用 minecraft-server 插件或联系管理员）",
                        "unavailable");
            }
            long todayStart = java.time.LocalDate.now()
                    .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            if (window.get().lastSeenAt() < todayStart) {
                return Decision.denied("需要今天登录过服务器后才能发起投票", source);
            }
        }
        long pending = proposals.countByProposer(userId, online.yudream.base.plugin.polls.domain.ProposalStatus.PENDING);
        if (settings.proposalMaxPending() > 0 && pending >= settings.proposalMaxPending()) {
            return Decision.denied("待审核的投票申请已达上限（" + settings.proposalMaxPending() + " 个）", source);
        }
        return Decision.ok(source);
    }

    /**
     * 玩家活动窗口：通过 minecraft-server 插件的导出服务读取。
     * 所有服务器都没有记录时返回 empty，表示「无法判定」而不是「不满足」。
     */
    private Optional<OnlineWindow> onlineWindow(String userId) {
        try {
            Optional<PluginUserProfile> profile = context.framework().users().findById(parseUserId(userId));
            if (profile.isEmpty() || profile.get().username() == null || profile.get().username().isBlank()) {
                return Optional.empty();
            }
            String playerName = profile.get().username();
            Class<?> serviceType = Class.forName("online.yudream.base.plugin.minecraft.api.PluginMinecraftService");
            @SuppressWarnings("unchecked")
            Optional<Object> service = (Optional<Object>) (Optional<?>) context
                    .service("minecraft-server", (Class<Object>) serviceType);
            if (service.isEmpty()) {
                return Optional.empty();
            }
            Object instance = service.get();
            java.lang.reflect.Method servers = serviceType.getMethod("minecraftServers", boolean.class);
            @SuppressWarnings("unchecked")
            List<Object> serverList = (List<Object>) servers.invoke(instance, true);
            java.lang.reflect.Method activities = serviceType.getMethod("minecraftPlayerActivities",
                    String.class, int.class, int.class);
            long firstSeen = 0;
            long lastSeen = 0;
            for (Object server : serverList) {
                java.lang.reflect.Method serverId = server.getClass().getMethod("id");
                Object id = serverId.invoke(server);
                if (id == null) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                List<Object> records = (List<Object>) activities.invoke(instance, String.valueOf(id), 1, 200);
                if (records == null) {
                    continue;
                }
                for (Object record : records) {
                    java.lang.reflect.Method name = record.getClass().getMethod("playerName");
                    Object value = name.invoke(record);
                    if (value == null || !playerName.equalsIgnoreCase(String.valueOf(value))) {
                        continue;
                    }
                    long joined = lng(record, "lastJoinedAt");
                    long quit = lng(record, "lastQuitAt");
                    long total = lng(record, "totalOnlineMillis");
                    long since = firstSeen == 0 ? 0 : firstSeen;
                    // 已知最早进服时间：无法精确回溯首次登录，用「最近登录 - 累计在线时长」近似
                    long approxFirst = joined > 0 ? joined - total : 0;
                    if (approxFirst > 0 && (since == 0 || approxFirst < since)) {
                        since = approxFirst;
                    }
                    long latest = Math.max(joined, quit);
                    if (latest > lastSeen) {
                        lastSeen = latest;
                    }
                    firstSeen = since;
                }
            }
            if (firstSeen == 0 && lastSeen == 0) {
                return Optional.empty();
            }
            return Optional.of(new OnlineWindow(firstSeen, lastSeen));
        }
        catch (ClassNotFoundException | NoSuchMethodException e) {
            return Optional.empty();
        }
        catch (ReflectiveOperationException | RuntimeException e) {
            context.framework().toString();
            return Optional.empty();
        }
    }

    private static long lng(Object record, String getter) {
        try {
            Object value = record.getClass().getMethod(getter).invoke(record);
            return value instanceof Number number ? number.longValue() : 0L;
        }
        catch (ReflectiveOperationException e) {
            return 0L;
        }
    }

    private static Long parseUserId(String userId) {
        try {
            return Long.parseLong(String.valueOf(userId).trim());
        }
        catch (NumberFormatException e) {
            return null;
        }
    }

    private record OnlineWindow(long firstSeenAt, long lastSeenAt) {
    }
}

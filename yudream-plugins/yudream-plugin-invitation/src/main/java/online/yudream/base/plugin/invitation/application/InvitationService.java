package online.yudream.base.plugin.invitation.application;

import online.yudream.base.plugin.accountrisk.api.AccountRiskApi;
import online.yudream.base.plugin.invitation.api.InvitationApi;
import online.yudream.base.plugin.invitation.infrastructure.InvitationRepository;
import online.yudream.base.plugin.registrationprovision.api.WebsiteRoles;
import online.yudream.base.plugin.rewarddelivery.api.RewardDeliveryApi;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

public final class InvitationService implements InvitationApi {
    static final long QUALIFY_MS = Duration.ofHours(24).toMillis();
    /** 冷却期与旧码保留期相等：下次能改时上一个旧码正好释放，每人同时最多占用两个码。 */
    static final long CHANGE_COOLDOWN = Duration.ofDays(30).toMillis();
    static final long OLD_CODE_GRACE = CHANGE_COOLDOWN;
    private static final int LIST_PAGE = 20;
    private static final String QUALIFIED = "QUALIFIED";

    /**
     * 宿主文档库没有“不存在才写入”，唯一性靠先查后写，因此全部写操作共用一把锁。
     * 用驻留字符串而不是 this：插件热重载时新旧实例由不同类加载器加载，字符串常量仍是 JVM 内同一个对象。
     * 仅限单个后端进程；若以后多实例部署，需要改成数据库唯一约束。
     */
    private static final Object LOCK = "online.yudream.base.plugin.invitation.lock".intern();

    private final PluginContext context;
    private final InvitationRepository repository;
    private final AttemptLimiter userAttempts = new AttemptLimiter(10);
    private final AttemptLimiter addressAttempts = new AttemptLimiter(30);

    public InvitationService(PluginContext context, InvitationRepository repository) {
        this.context = context;
        this.repository = repository;
    }

    // ---- 我的邀请码 ----

    /** 个人中心所需的全部信息；已开通的主号首次读取时自动生成邀请码。 */
    public Map<String, Object> mine(String user, int page) {
        String owner = id(user);
        Map<String, Object> out = new LinkedHashMap<>();
        boolean eligible = active(owner) && !roles().primaryName(owner).isBlank();
        out.put("eligible", eligible);
        if (eligible) {
            Map<String, Object> player = playerWithCode(owner);
            long now = System.currentTimeMillis();
            long next = nextChangeAt(player);
            out.put("code", player.get("code"));
            out.put("canChange", next <= now);
            if (next > now) out.put("nextChangeAt", next);
            if (num(player.get("previousUntil")) > now) {
                out.put("previousCode", player.get("previousCode"));
                out.put("previousUntil", player.get("previousUntil"));
            }
        } else {
            out.put("message", "开通游戏账号后即可获得邀请码");
        }
        out.put("cooldownDays", Duration.ofMillis(CHANGE_COOLDOWN).toDays());
        out.put("qualifyHours", Duration.ofMillis(QUALIFY_MS).toHours());
        effectiveRelation(owner).ifPresent(row -> out.put("inviter",
                Map.of("name", displayName(String.valueOf(row.get("inviterUserId"))), "boundAt", num(row.get("createdAt")))));

        List<Map<String, Object>> invited = repository.relationsByInviter(owner).stream()
                .sorted(Comparator.comparingLong((Map<String, Object> row) -> num(row.get("createdAt"))).reversed()).toList();
        out.put("invitedTotal", invited.size());
        out.put("qualifiedTotal", (int) invited.stream().filter(InvitationService::qualified).count());
        out.put("pageSize", LIST_PAGE);
        out.put("invited", invited.stream().skip((long) (Math.max(page, 1) - 1) * LIST_PAGE).limit(LIST_PAGE).map(row -> {
            String invitee = String.valueOf(row.get("inviteeUserId"));
            return Map.of("name", displayName(invitee), "joined", !roles().primaryName(invitee).isBlank(),
                    "qualified", qualified(row), "boundAt", num(row.get("createdAt")));
        }).toList());
        return out;
    }

    private Map<String, Object> playerWithCode(String owner) {
        var existing = repository.player(owner);
        if (existing.isPresent()) return existing.get();
        synchronized (LOCK) {
            existing = repository.player(owner);
            if (existing.isPresent()) return existing.get();
            String code;
            do code = CodeRules.generate(); while (holder(CodeRules.key(code)).isPresent());
            Map<String, Object> player = new LinkedHashMap<>();
            player.put("code", code);
            player.put("codeKey", CodeRules.key(code));
            player.put("createdAt", System.currentTimeMillis());
            repository.claimCode(CodeRules.key(code), owner);
            repository.savePlayer(owner, player);
            return player;
        }
    }

    public void changeCode(String user, String raw, String address) {
        String owner = id(user);
        limit(owner, address);
        if (!active(owner) || roles().primaryName(owner).isBlank())
            throw new InvitationException(403, "开通游戏账号后才能设置邀请码");
        String code = CodeRules.display(raw);
        String key = CodeRules.key(raw);
        if (key.isEmpty()) throw new InvitationException(400, CodeRules.FORMAT);
        if (CodeRules.forbidden(key)) throw new InvitationException(400, "邀请码含有保留词或不合适的内容，请换一个");
        if (belongsToOtherPlayer(owner, code))
            throw new InvitationException(409, "这是其他玩家的游戏 ID，请换一个");
        playerWithCode(owner);
        synchronized (LOCK) {
            Map<String, Object> player = new LinkedHashMap<>(repository.player(owner).orElseThrow());
            long now = System.currentTimeMillis();
            if (!key.equals(player.get("codeKey"))) {
                long next = nextChangeAt(player);
                if (next > now) {
                    long days = Math.ceilDiv(next - now, Duration.ofDays(1).toMillis());
                    throw new InvitationException(409, "邀请码每 " + Duration.ofMillis(CHANGE_COOLDOWN).toDays()
                            + " 天只能修改一次，约 " + days + " 天后可再次修改");
                }
                if (holder(key).filter(other -> !owner.equals(other)).isPresent())
                    throw new InvitationException(409, "该邀请码已被使用，请换一个");
                player.put("previousCode", player.get("code"));
                player.put("previousKey", player.get("codeKey"));
                player.put("previousUntil", now + OLD_CODE_GRACE);
                player.put("changedAt", now);
                player.put("codeKey", key);
                // 先占码再改玩家文档：中途失败时占码记录不被玩家文档承认，等于没占。
                repository.claimCode(key, owner);
            }
            player.put("code", code);
            repository.savePlayer(owner, player);
        }
    }

    /** 邀请码当前的持有人：占码记录必须与持有人的玩家文档一致（当前码，或保留期内的旧码）。 */
    private Optional<String> holder(String key) {
        return repository.codeHolder(key).filter(owner -> repository.player(owner).filter(player ->
                key.equals(player.get("codeKey"))
                        || key.equals(player.get("previousKey")) && num(player.get("previousUntil")) > System.currentTimeMillis()
        ).isPresent());
    }

    private static long nextChangeAt(Map<String, Object> player) {
        long changedAt = num(player.get("changedAt"));
        return changedAt == 0 ? 0 : changedAt + CHANGE_COOLDOWN;
    }

    /** 官网用户名即游戏 ID，不区分大小写。 */
    private boolean belongsToOtherPlayer(String owner, String code) {
        var users = context.framework().users();
        return users.findByUsername(code).or(() -> users.findByUsername(code.toLowerCase(java.util.Locale.ROOT)))
                .filter(user -> !owner.equals(String.valueOf(user.id()))).isPresent();
    }

    // ---- 查询与绑定 ----

    /** 只返回邀请人的游戏 ID。 */
    public Map<String, Object> lookup(String user, String raw, String address) {
        String invitee = id(user);
        limit(invitee, address);
        return Map.of("inviterName", roles().primaryName(inviterOf(raw, invitee)));
    }

    /** 由被邀请人本人提交邀请码；一旦绑定永久锁定。 */
    public Map<String, Object> bindByCode(String user, String raw, String address) {
        String invitee = id(user);
        limit(invitee, address);
        if (!active(invitee)) throw new InvitationException(403, "当前官网账号不可用");
        synchronized (LOCK) {
            String inviter = inviterOf(raw, invitee);
            Map<String, Object> result = Map.of("inviterName", roles().primaryName(inviter));
            var locked = effectiveRelation(invitee);
            if (locked.isPresent()) {
                if (inviter.equals(locked.get().get("inviterUserId"))) return result;
                throw new InvitationException(409, "你已经绑定过邀请人，不能更改");
            }
            if (invitedUnder(invitee, inviter))
                throw new InvitationException(409, "对方是由你邀请来的，不能互相邀请");
            context.service("account-risk", AccountRiskApi.class)
                    .filter(risk -> "BLOCKED".equals(risk.decision(invitee).status())).ifPresent(risk -> {
                        throw new InvitationException(409, "账号处于风控限制，暂时不能绑定邀请人");
                    });
            Map<String, Object> relation = new LinkedHashMap<>();
            relation.put("id", "invitee:" + invitee);
            relation.put("inviterUserId", inviter);
            relation.put("inviteeUserId", invitee);
            relation.put("status", "PENDING");
            relation.put("playMs", 0L);
            relation.put("code", CodeRules.key(raw));
            relation.put("createdAt", System.currentTimeMillis());
            repository.saveRelation(relation);
            return result;
        }
    }

    private String inviterOf(String raw, String invitee) {
        String key = CodeRules.key(raw);
        if (key.isEmpty()) throw new InvitationException(400, CodeRules.FORMAT);
        String inviter = holder(key).filter(owner -> active(owner) && !roles().primaryName(owner).isBlank())
                .orElseThrow(() -> new InvitationException(404, "邀请码不存在或已失效，请向好友确认"));
        if (inviter.equals(invitee)) throw new InvitationException(409, "不能填写自己的邀请码");
        return inviter;
    }

    /** 沿邀请链向上查：inviter 的上级里已经有 invitee 时，再绑定就会成环。 */
    private boolean invitedUnder(String invitee, String inviter) {
        Set<String> seen = new HashSet<>(Set.of(inviter));
        var queue = new ArrayDeque<>(seen);
        while (!queue.isEmpty()) {
            for (Map<String, Object> row : repository.relationsByInvitee(queue.remove())) {
                String above = String.valueOf(row.get("inviterUserId"));
                if (above.equals(invitee)) return true;
                if (seen.add(above)) queue.add(above);
            }
        }
        return false;
    }

    private void limit(String user, String address) {
        if (!userAttempts.allow(user) || !address.isBlank() && !addressAttempts.allow(address))
            throw new InvitationException(429, "操作太频繁，请 1 分钟后再试");
    }

    // ---- 关系、达标与奖励 ----

    /** 旧数据里同一被邀请人可能有多条：已达标（已发奖）的优先，其次最早的一条生效。 */
    private static final Comparator<Map<String, Object>> EFFECTIVE_FIRST =
            Comparator.comparing((Map<String, Object> row) -> !qualified(row))
                    .thenComparingLong(row -> num(row.get("createdAt")))
                    .thenComparing(row -> String.valueOf(row.get("id")));

    private Optional<Map<String, Object>> effectiveRelation(String invitee) {
        return repository.relationsByInvitee(invitee).stream().min(EFFECTIVE_FIRST);
    }

    @Override
    public void reportPlaytime(String inviteeUserId, long playMs) {
        String invitee = id(inviteeUserId);
        synchronized (LOCK) {
            var found = effectiveRelation(invitee);
            if (found.isEmpty()) return;
            Map<String, Object> relation = new LinkedHashMap<>(found.get());
            long total = Math.max(num(relation.get("playMs")), Math.max(0, playMs));
            relation.put("playMs", total);
            if (!qualified(relation) && total >= QUALIFY_MS) {
                relation.put("status", QUALIFIED);
                relation.put("qualifiedAt", System.currentTimeMillis());
                relation.put("rewardPending", true);
            }
            // 先记录达标再发奖；发奖失败时保留 rewardPending，下次上报补发。事件编号固定，重复提交由奖励插件去重。
            repository.saveRelation(relation);
            if (Boolean.TRUE.equals(relation.get("rewardPending")) && submitReward(relation)) {
                relation.put("rewardPending", false);
                repository.saveRelation(relation);
            }
        }
    }

    private boolean submitReward(Map<String, Object> relation) {
        String invitee = String.valueOf(relation.get("inviteeUserId"));
        try {
            var rewards = context.service("reward-delivery", RewardDeliveryApi.class);
            if (rewards.isEmpty()) return false;
            rewards.get().submit(new RewardDeliveryApi.RewardEvent("invite:each:" + invitee, "invitation",
                    String.valueOf(relation.get("inviterUserId")), "CNY", BigDecimal.valueOf(1000), "invite-each",
                    Map.of("inviteeUserId", invitee)));
            return true;
        } catch (RuntimeException error) {
            System.getLogger("invitation").log(System.Logger.Level.WARNING, "邀请奖励提交失败，等待下次上报重试: invitee=" + invitee, error);
            return false;
        }
    }

    @Override
    public Map<String, Object> summary(String userId) {
        List<Relation> relations = relations(userId);
        int qualified = (int) relations.stream().filter(row -> QUALIFIED.equals(row.status())).count();
        return Map.of("userId", id(userId), "boundCount", relations.size(), "qualifiedCount", qualified,
                "pendingCount", relations.size() - qualified);
    }

    @Override
    public List<Relation> relations(String userId) {
        return repository.relationsByInviter(id(userId)).stream().map(row -> new Relation(
                String.valueOf(row.get("inviterUserId")), String.valueOf(row.get("inviteeUserId")),
                String.valueOf(row.getOrDefault("status", "PENDING")), num(row.get("playMs")), num(row.get("qualifiedAt")))).toList();
    }

    /** 只读：列出拥有多个邀请人的被邀请人，供人工核对，不修改数据。 */
    public Map<String, Object> duplicates() {
        Map<String, List<Map<String, Object>>> byInvitee = new TreeMap<>();
        for (var row : repository.relations())
            byInvitee.computeIfAbsent(String.valueOf(row.get("inviteeUserId")), key -> new ArrayList<>()).add(row);
        var records = byInvitee.entrySet().stream().filter(entry -> entry.getValue().size() > 1).map(entry -> {
            var rows = entry.getValue().stream().sorted(EFFECTIVE_FIRST).toList();
            return Map.of("inviteeUserId", entry.getKey(), "effectiveInviterUserId", rows.getFirst().get("inviterUserId"),
                    "relations", rows);
        }).toList();
        return Map.of("total", records.size(), "records", records);
    }

    // ---- 账号 ----

    private WebsiteRoles roles() {
        if (!context.dependencyAvailable("registration-provision")) throw rolesUnavailable();
        return context.service("registration-provision", WebsiteRoles.class).orElseThrow(InvitationService::rolesUnavailable);
    }

    private static InvitationException rolesUnavailable() {
        return new InvitationException(503, "官网角色服务暂不可用，请稍后再试");
    }

    private boolean active(String userId) {
        return profile(userId).filter(user -> "ACTIVE".equals(user.status())).isPresent();
    }

    private Optional<PluginUserProfile> profile(String userId) {
        return context.framework().users().findById(Long.valueOf(userId));
    }

    /** 已开通时为主号游戏 ID；还没开通时用注册时填写的游戏 ID（官网用户名）。 */
    private String displayName(String userId) {
        String primary = roles().primaryName(userId);
        return primary.isBlank() ? profile(userId).map(PluginUserProfile::username).orElse("已注销玩家") : primary;
    }

    private static boolean qualified(Map<String, Object> row) {
        return QUALIFIED.equals(row.get("status"));
    }

    private static String id(String value) {
        if (value == null || !value.trim().matches("[1-9][0-9]{0,18}")) throw new InvitationException(400, "userId 无效");
        return value.trim();
    }

    private static long num(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }
}

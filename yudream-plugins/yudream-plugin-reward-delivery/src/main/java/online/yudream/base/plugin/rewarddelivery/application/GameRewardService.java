package online.yudream.base.plugin.rewarddelivery.application;

import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.invitation.api.InvitationApi;
import online.yudream.base.plugin.polls.api.PollsApi;
import online.yudream.base.plugin.registrationprovision.api.WebsiteRoles;
import online.yudream.base.plugin.rewarddelivery.infrastructure.GameRewardRepository;
import online.yudream.base.plugin.spi.core.PluginContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 三连与新手奖励的唯一账本。规则照旧官网：每个宣传视频每人一次，按官网账号、B 站 UID、游戏 UUID 任一命中即算领过；
 * 新手礼包每个主号一次。邀请奖励只发给邀请人的主号：每位达标好友一份，达到人数再发里程碑。
 *
 * <p>一份奖励只有三种去向：OPEN（交给了某一台服，正在发或等待补发）、DELIVERED（发完）、REVIEW（说不清有没有发出去，等管理员）。
 * OPEN 的奖励只会再次交给同一台服的同一个角色，编号 claim 不变，由游戏端按 claim 判断哪些步骤已做过；
 * 别的服永远拿不到，除非管理员重新发放。</p>
 */
public final class GameRewardService {
    public static final String OPEN = "OPEN", DELIVERED = "DELIVERED", REVIEW = "REVIEW", LEGACY = "LEGACY";
    static final long READY_WINDOW = 10 * 60_000L;
    /** 与邀请插件相同：文档库没有「不存在才写入」，单个后端进程内用驻留字符串加锁，热重载时新旧实例也共用。 */
    private static final Object LOCK = "online.yudream.base.plugin.rewarddelivery.game.lock".intern();

    private final PluginContext context;
    private final GameRewardRepository repository;
    private final GameKits kits;
    private final BridgeAccess access;
    /** 上次提醒玩家扫码的时间，免得换服、重连时反复刷屏；重启后重新算。 */
    private final Map<String, Long> noticed = new java.util.concurrent.ConcurrentHashMap<>();

    public GameRewardService(PluginContext context, GameRewardRepository repository, GameKits kits, BridgeAccess access) {
        this.context = context; this.repository = repository; this.kits = kits; this.access = access;
    }

    /** 玩家在线时由游戏服调用：返回这台服现在要发给这个角色的全部奖励，可放心重复调用。 */
    public Map<String, Object> sync(String playerUuid, String instance, String server) {
        String uuid = uuid(playerUuid);
        if (!instance.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("游戏服编号无效");
        if (!access.enabled()) return Map.of("enabled", false, "grants", List.of(), "message", "发奖还没有开放。完成情况已经记下，开放后进服会自动补发。");
        var role = role(uuid);
        if (role.isEmpty()) return Map.of("enabled", true, "registered", false, "grants", List.of());
        String owner = role.get().owner();
        List<String> uuids = uuids(owner, uuid);
        var completions = triple().map(api -> api.completions(owner)).orElse(List.of());
        String notice = triple().map(api -> autoCheck(api, owner, uuids, completions)).orElse("");
        synchronized (LOCK) {
            var out = new ArrayList<Map<String, Object>>();
            for (var grant : repository.grantsOf(owner)) {
                if (!OPEN.equals(grant.get("status"))) continue;
                // 管理员重新发放的：由这位玩家第一个进服的角色和所在的服接手
                if ("".equals(grant.get("instance")) && repository.update(grant, Map.of("instance", instance, "server", server, "uuid", uuid, "player", role.get().name())))
                    grant = repository.grant(String.valueOf(grant.get("id"))).orElseThrow();
                if (instance.equals(grant.get("instance")) && uuid.equals(grant.get("uuid"))) out.add(view(grant));
            }
            if (role.get().primary()) open(out, GameKits.NEWBIE, GameKits.NEWBIE, "", owner, uuid, role.get().name(), uuids, instance, server);
            for (var done : completions) open(out, GameKits.TRIPLE, done.bvid(), done.mid(), owner, uuid, role.get().name(), uuids, instance, server);
            if (role.get().primary()) for (var due : invites(owner, uuids)) open(out, GameKits.INVITE, due.subject(), "", due.kit(), owner, uuid, role.get().name(), uuids, instance, server);
            return Map.of("enabled", true, "registered", true, "grants", out, "notice", notice, "message", out.isEmpty() ? why(owner, !completions.isEmpty()) : "");
        }
    }

    /** 没有东西可发时告诉玩家真实原因；空字符串表示确实都领过了，或还没有完成任何视频。 */
    private String why(String owner, boolean completed) {
        var mine = repository.grantsOf(owner);
        for (var grant : mine) if (OPEN.equals(grant.get("status")))
            return "有一份奖励已经交给" + grant.get("server") + "的" + grant.get("player") + "，还没有发完。请用这个角色进那台服领取，进不去就联系管理员。";
        if (mine.stream().anyMatch(grant -> REVIEW.equals(grant.get("status")))) return "有一份奖励没法确认是否到账，正在等管理员核对，不用重复操作。";
        return completed && GameKits.empty(kits.view(GameKits.TRIPLE)) ? "三连奖励的内容还没有配置好，配好后进服会自动补发。" : "";
    }

    /** 还有没领的宣传视频时，请三连插件排队自动检测；检测不了就返回给玩家看的原因，不能悄悄不发。 */
    private String autoCheck(BilibiliTripleApi api, String owner, List<String> uuids, List<BilibiliTripleApi.Completion> completions) {
        if (!api.enabled() || GameKits.empty(kits.view(GameKits.TRIPLE))) return "";
        String mid = api.savedLogin(owner).map(BilibiliTripleApi.SavedLogin::mid).orElse("");
        var open = api.promoVideos().stream().map(BilibiliTripleApi.PromoVideo::bvid)
                // 已经核验过、马上就会发奖的不用再查
                .filter(bvid -> completions.stream().noneMatch(done -> done.bvid().equals(bvid)))
                .filter(bvid -> !repository.taken(keys(GameKits.TRIPLE, bvid, owner, mid, uuids))).toList();
        if (open.isEmpty()) return "";
        return switch (api.autoCheck(owner, open)) {
            case "rescan" -> remind(owner, 10, "你的 B 站登录已失效，三连不能自动检测了。输入 /gw bind 重新扫一次码就能恢复。");
            case "unavailable" -> remind(owner, 24 * 60, "官网暂时不能自动检测三连，已完成的奖励不会丢，恢复后会补发。");
            // 旧站的登录没有搬过来：以前核验过 B 站的玩家要重新扫一次
            case "none" -> api.account(owner).isEmpty() ? "" : remind(owner, 24 * 60, "三连自动检测需要重新扫一次码：输入 /gw bind。扫过以后，新视频会在进服时自动检测并发奖。");
            default -> "";
        };
    }
    private String remind(String owner, long minutes, String text) {
        long now = System.currentTimeMillis();
        boolean[] first = {false};
        noticed.compute(owner, (key, last) -> { if (last != null && now - last < minutes * 60_000L) return last; first[0] = true; return now; });
        return first[0] ? text : "";
    }

    private void open(List<Map<String, Object>> out, String type, String subject, String mid, String owner, String uuid, String name,
                      List<String> uuids, String instance, String server) {
        open(out, type, subject, mid, kits.view(type), owner, uuid, name, uuids, instance, server);
    }
    private void open(List<Map<String, Object>> out, String type, String subject, String mid, Map<String, Object> kit, String owner, String uuid, String name,
                      List<String> uuids, String instance, String server) {
        if (repository.taken(keys(type, subject, owner, mid, uuids))) return;
        if (GameKits.empty(kit)) return;
        Map<String, Object> grant = new LinkedHashMap<>();
        grant.put("id", type + ":" + subject + ":" + owner);
        grant.put("type", type);
        grant.put("subject", subject);
        grant.put("owner", owner);
        grant.put("mid", mid);
        grant.put("uuid", uuid);
        grant.put("player", name);
        grant.put("keys", keys(type, subject, owner, mid, uuids));
        // 内容在发放时定下来：之后改礼包不影响已经开始发的这一份
        grant.put("kit", kit);
        grant.put("status", OPEN);
        grant.put("claim", UUID.randomUUID().toString());
        grant.put("instance", instance);
        grant.put("server", server);
        grant.put("done", List.of());
        grant.put("note", "");
        grant.put("revision", 0L);
        grant.put("createdAt", System.currentTimeMillis());
        grant.put("updatedAt", System.currentTimeMillis());
        repository.create(grant);
        out.add(view(grant));
    }

    // ---- 邀请奖励 ----
    static final int INVITE_EACH = 1000;
    record Milestone(int level, int vault, int points) {}
    /** 金额照旧官网。 */
    static final List<Milestone> MILESTONES = List.of(new Milestone(3, 1000, 0), new Milestone(5, 5000, 0), new Milestone(10, 10000, 100),
            new Milestone(15, 15000, 150), new Milestone(20, 20000, 200));
    private record Due(String subject, Map<String, Object> kit) {}
    /** 达标人数：新站达标的好友，加上旧站发过奖、但在新站没对上账号的好友。 */
    private static Set<String> counted(List<InvitationApi.Relation> relations, List<Map<String, Object>> mine) {
        var out = new LinkedHashSet<String>();
        mine.stream().filter(grant -> GameKits.INVITE.equals(grant.get("type"))).map(grant -> String.valueOf(grant.get("subject"))).filter(subject -> subject.startsWith("each:")).forEach(out::add);
        relations.stream().filter(InvitationApi.Relation::qualified).forEach(relation -> out.add("each:" + relation.inviteeUserId()));
        return out;
    }
    /** 这位邀请人现在该发、还没有记录的邀请奖励。 */
    private List<Due> invites(String owner, List<String> uuids) {
        var api = invitation();
        if (api.isEmpty()) return List.of();
        var relations = api.get().relations(owner);
        var mine = repository.grantsOf(owner);
        int count = counted(relations, mine).size();
        if (count == 0) return List.of();
        var known = mine.stream().filter(grant -> GameKits.INVITE.equals(grant.get("type"))).map(grant -> String.valueOf(grant.get("subject"))).collect(java.util.stream.Collectors.toSet());
        var out = new ArrayList<Due>();
        // 旧站导入的关系，每人奖励在旧站都发过了，只计入人数
        for (var relation : relations) if (relation.qualified() && !relation.legacy())
            due(out, known, "each:" + relation.inviteeUserId(), GameKits.invite("邀请 " + relation.inviteeName(), INVITE_EACH, 0), owner, uuids);
        for (var level : MILESTONES) if (count >= level.level())
            due(out, known, "ms:" + level.level(), GameKits.invite("邀请满 " + level.level() + " 人", level.vault(), level.points()), owner, uuids);
        return out;
    }
    private void due(List<Due> out, Set<String> known, String subject, Map<String, Object> kit, String owner, List<String> uuids) {
        if (!known.contains(subject) && !repository.taken(keys(GameKits.INVITE, subject, owner, "", uuids))) out.add(new Due(subject, kit));
    }
    /**
     * 游戏服定时上报在线玩家的累计时长，只用来判断被邀请人有没有达标；只看主号。
     * 达标后邀请人会出现在 {@link #ready()} 里，由游戏服马上发奖。
     */
    public Map<String, Object> playtime(String instance, Map<?, ?> players) {
        if (!instance.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("游戏服编号无效");
        if (players.size() > 1000) throw new IllegalArgumentException("一次上报的玩家过多");
        var api = invitation();
        if (api.isEmpty()) return Map.of("accepted", 0);
        int accepted = 0;
        for (var entry : players.entrySet()) {
            if (!(entry.getValue() instanceof Number total) || total.longValue() < 0) continue;
            try {
                var role = role(uuid(String.valueOf(entry.getKey()))).filter(WebsiteRoles.RoleLogin::primary);
                if (role.isEmpty()) continue;
                api.get().reportOnline(role.get().owner(), instance, total.longValue());
                accepted++;
            } catch (IllegalArgumentException invalid) { /* 单个玩家的数据不对，不影响其他人 */ }
        }
        return Map.of("accepted", accepted);
    }
    /** 游戏内 /yq 菜单。 */
    public Map<String, Object> invitePanel(String playerUuid) {
        var role = role(uuid(playerUuid));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("registered", role.isPresent());
        if (role.isEmpty()) return out;
        String owner = role.get().owner();
        var api = invitation().orElseThrow(() -> new IllegalStateException("邀请功能暂不可用，请稍后再试"));
        var relations = api.relations(owner);
        var mine = repository.grantsOf(owner);
        var states = new java.util.HashMap<String, String>();
        mine.stream().filter(grant -> GameKits.INVITE.equals(grant.get("type"))).forEach(grant -> states.put(String.valueOf(grant.get("subject")), String.valueOf(grant.get("status"))));
        int count = counted(relations, mine).size();
        out.put("primary", role.get().primary());
        out.put("enabled", access.enabled());
        out.put("code", api.code(owner));
        out.put("inviter", api.inviterName(owner));
        out.put("qualifyHours", api.qualifyMs() / 3_600_000);
        out.put("qualified", count);
        out.put("invitees", relations.stream().sorted(java.util.Comparator.comparingLong(InvitationApi.Relation::boundAt).reversed()).limit(36).map(relation -> Map.of(
                "name", relation.inviteeName(), "boundAt", relation.boundAt(), "qualified", relation.qualified(), "minutes", relation.playMs() / 60_000,
                "state", relation.legacy() ? LEGACY : states.getOrDefault("each:" + relation.inviteeUserId(), ""))).toList());
        out.put("milestones", MILESTONES.stream().map(level -> Map.of("level", level.level(), "vault", level.vault(), "points", level.points(),
                "reached", count >= level.level(), "state", states.getOrDefault("ms:" + level.level(), ""))).toList());
        out.put("each", INVITE_EACH);
        return out;
    }
    // ---- 投票提醒 ----
    /** open 是正在进行的投票，用来广播新投票；pending 是这些玩家还没投的。 */
    public Map<String, Object> polls(List<String> players) {
        var api = context.service("polls", PollsApi.class);
        if (api.isEmpty()) return Map.of("open", List.of(), "pending", Map.of());
        var open = api.get().open();
        Map<String, Object> pending = new LinkedHashMap<>();
        if (!open.isEmpty()) for (String player : players.subList(0, Math.min(players.size(), 50))) {
            var titles = role(uuid(player)).map(role -> api.get().pending(role.owner()).stream().map(PollsApi.OpenPoll::title).toList()).orElse(List.of());
            if (!titles.isEmpty()) pending.put(player, titles);
        }
        return Map.of("open", open.stream().map(poll -> Map.of("id", poll.id(), "title", poll.title())).toList(), "pending", pending);
    }
    static List<String> keys(String type, String subject, String owner, String mid, List<String> uuids) {
        String prefix = type + ":" + subject + ":";
        var keys = new LinkedHashSet<String>();
        keys.add(prefix + "o:" + owner);
        if (!mid.isBlank()) keys.add(prefix + "b:" + mid);
        uuids.forEach(uuid -> keys.add(prefix + "p:" + uuid));
        return List.copyOf(keys);
    }

    private static Map<String, Object> view(Map<String, Object> grant) {
        return Map.of("id", grant.get("id"), "claim", grant.get("claim"), "type", grant.get("type"), "subject", grant.get("subject"), "uuid", grant.get("uuid"),
                "kit", grant.get("kit"), "steps", GameKits.steps(kitOf(grant)), "done", grant.get("done"));
    }

    @SuppressWarnings("unchecked") private static Map<String, Object> kitOf(Map<String, Object> grant) { return (Map<String, Object>) grant.get("kit"); }

    /** 游戏服回报进度，可重复提交。返回这份奖励当前的状态；claim 对不上说明管理员已改派，游戏端应丢弃本地记录。 */
    public Map<String, Object> report(String id, String claim, String instance, List<String> done, String status, String note) {
        if (!List.of(OPEN, DELIVERED, REVIEW).contains(status)) throw new IllegalArgumentException("发放状态无效");
        synchronized (LOCK) {
            var grant = repository.grant(id).orElse(null);
            if (grant == null || LEGACY.equals(grant.get("status")) || !claim.equals(grant.get("claim")) || !instance.equals(grant.get("instance")))
                return Map.of("status", "UNKNOWN");
            if (!OPEN.equals(grant.get("status"))) return Map.of("status", grant.get("status"));
            var steps = GameKits.steps(kitOf(grant));
            var merged = new LinkedHashSet<String>();
            GameKits.list(grant.get("done")).forEach(step -> merged.add(String.valueOf(step)));
            done.stream().filter(steps::contains).forEach(merged::add);
            // 是否发完由官网按步骤核对，不只听游戏端的结论
            String next = merged.containsAll(steps) ? DELIVERED : DELIVERED.equals(status) ? REVIEW : status;
            if (!repository.update(grant, Map.of("done", List.copyOf(merged), "status", next, "note", note.length() > 300 ? note.substring(0, 300) : note)))
                throw new IllegalStateException("奖励记录正在变更，请重试");
            return Map.of("status", next);
        }
    }

    /** 最近核验完三连、还没领的玩家角色；游戏服据此给在线玩家立即发放。错过也没关系，进服时会补。 */
    public List<String> ready() {
        if (!access.enabled()) return List.of();
        var out = new LinkedHashSet<String>();
        for (var done : triple().map(api -> api.recentCompletions(System.currentTimeMillis() - READY_WINDOW)).orElse(List.of())) {
            var uuids = roles().roleLogins(done.userId()).stream().filter(role -> !role.locked()).map(role -> compact(role.uuid())).toList();
            if (!repository.taken(keys(GameKits.TRIPLE, done.bvid(), done.userId(), done.mid(), uuids))) out.addAll(uuids);
        }
        // 刚有好友达标的邀请人：只发给主号
        invitation().map(api -> api.recentlyQualified(System.currentTimeMillis() - READY_WINDOW)).orElse(List.of()).forEach(owner -> {
            var logins = roles().roleLogins(owner);
            var uuids = logins.stream().map(role -> compact(role.uuid())).toList();
            if (logins.stream().anyMatch(role -> role.primary() && !role.locked()) && !invites(owner, uuids).isEmpty())
                logins.stream().filter(role -> role.primary() && !role.locked()).forEach(role -> out.add(compact(role.uuid())));
        });
        // 刚发现登录失效、还没提醒过的也叫一声，游戏服随后调用 sync 会拿到提醒
        triple().map(api -> api.recentlyExpired(System.currentTimeMillis() - READY_WINDOW)).orElse(Map.of()).forEach((owner, at) -> {
            if (noticed.getOrDefault(owner, 0L) < at) roles().roleLogins(owner).stream().filter(role -> !role.locked()).forEach(role -> out.add(compact(role.uuid())));
        });
        return List.copyOf(out);
    }

    /** 游戏内菜单所需的数据；字段沿用旧官网 gw-data 的名字。 */
    public Map<String, Object> menu(String playerUuid) {
        String uuid = uuid(playerUuid);
        Map<String, Object> out = new LinkedHashMap<>();
        var role = role(uuid);
        out.put("registered", role.isPresent());
        out.put("enabled", access.enabled());
        out.put("kits", kits.list());
        var api = triple().filter(BilibiliTripleApi::enabled);
        var videos = api.map(BilibiliTripleApi::promoVideos).orElse(List.of());
        var names = role.map(found -> uuids(found.owner(), uuid)).orElse(List.of());
        out.put("videos", videos.stream().map(video -> {
            String state = role.map(found -> videoState(found.owner(), video.bvid(), names)).orElse("");
            return Map.of("bvid", video.bvid(), "title", video.title(), "claimed", DELIVERED.equals(state), "state", state);
        }).toList());
        out.put("scanned", role.isPresent() && api.map(service -> service.scanActive(role.get().owner())).orElse(false));
        role.flatMap(found -> api.flatMap(service -> service.account(found.owner())))
                .ifPresent(account -> out.put("binding", Map.of("bilibili_uid", account.mid(), "bilibili_name", account.name())));
        out.put("login", role.flatMap(found -> api.flatMap(service -> service.savedLogin(found.owner()))).map(login -> login.usable() ? "saved" : "expired").orElse(""));
        return out;
    }

    /** OPEN 还在发，REVIEW 等核对，DELIVERED 领过（含旧站和小号领过的），空的是还没领。 */
    private String videoState(String owner, String bvid, List<String> uuids) {
        String own = repository.grant(GameKits.TRIPLE + ":" + bvid + ":" + owner).map(grant -> String.valueOf(grant.get("status"))).orElse("");
        if (OPEN.equals(own) || REVIEW.equals(own)) return own;
        return repository.taken(keys(GameKits.TRIPLE, bvid, owner, "", uuids)) ? DELIVERED : "";
    }

    public Map<String, Object> startScan(String playerUuid) { return requireTriple().startScan(owner(playerUuid)); }
    public Map<String, Object> pollScan(String playerUuid, String ticket) { return requireTriple().pollScan(owner(playerUuid), ticket); }

    /** 玩家在游戏里解绑：删除官网保存的 B 站登录。 */
    public Map<String, Object> forget(String playerUuid) { requireTriple().forgetLogin(owner(playerUuid)); return Map.of("forgotten", true); }

    /** 用玩家的扫码授权核验三连。完成记录由三连插件保存，随后游戏服调用 sync 领取。 */
    public Map<String, Object> check(String playerUuid) {
        String owner = owner(playerUuid);
        var api = requireTriple();
        if (!api.scanActive(owner)) return Map.of("needScan", true, "message", "请先扫码登录 B 站，再检测三连。");
        return api.verify(owner);
    }

    // ---- 官网个人页与后台 ----

    /** 本人的领奖记录；只给展示需要的字段。 */
    public List<Map<String, Object>> mine(String owner) {
        return repository.grantsOf(owner).stream().map(grant -> Map.of("type", grant.get("type"), "subject", grant.get("subject"),
                "status", grant.get("status"), "at", grant.getOrDefault("createdAt", 0L))).toList();
    }

    public Map<String, Object> adminList(String status, int page, int size) {
        if (!List.of(OPEN, DELIVERED, REVIEW, LEGACY).contains(status)) throw new IllegalArgumentException("状态无效");
        return Map.of("enabled", access.enabled(), "records", repository.grants(status, page, size));
    }

    /**
     * 管理员处理：close 认定已经发过；retry 把没确认完成的步骤重新发一次，换新编号，任何一台服都能接手。
     * retry 之前要确认原来那台服已停用或确实没发，否则可能重复。
     */
    public Map<String, Object> resolve(String id, String action, String reason, String actor) {
        if (reason == null || reason.isBlank() || reason.length() > 500) throw new IllegalArgumentException("请填写处理原因（最多 500 字）");
        synchronized (LOCK) {
            var grant = repository.grant(id).orElseThrow(() -> new IllegalArgumentException("奖励记录不存在"));
            if (!List.of(OPEN, REVIEW).contains(grant.get("status"))) throw new IllegalStateException("这份奖励已经结束，不能再处理");
            Map<String, Object> changes = switch (action) {
                case "close" -> Map.of("status", DELIVERED, "note", "管理员认定已发放");
                case "retry" -> Map.of("status", OPEN, "claim", UUID.randomUUID().toString(), "instance", "", "server", "", "note", "管理员重新发放");
                default -> throw new IllegalArgumentException("处理方式无效");
            };
            repository.audit(UUID.randomUUID().toString(), Map.of("grant", id, "action", action, "reason", reason, "actor", actor,
                    "before", String.valueOf(grant.get("status")), "claim", String.valueOf(grant.get("claim")), "at", System.currentTimeMillis()));
            if (!repository.update(grant, changes)) throw new IllegalStateException("奖励记录正在变更，请重试");
            return repository.grant(id).orElseThrow();
        }
    }

    // ---- 账号 ----

    private Optional<WebsiteRoles.RoleLogin> role(String uuid) { return roles().roleLogin(uuid).filter(role -> !role.locked()); }

    private String owner(String playerUuid) {
        return role(uuid(playerUuid)).map(WebsiteRoles.RoleLogin::owner).orElseThrow(() -> new IllegalStateException("这个游戏号还没有在官网开通，请先到官网注册"));
    }

    private List<String> uuids(String owner, String current) {
        var out = new LinkedHashSet<String>();
        out.add(current);
        roles().roleLogins(owner).forEach(role -> out.add(compact(role.uuid())));
        return List.copyOf(out);
    }

    private WebsiteRoles roles() {
        return context.service("registration-provision", WebsiteRoles.class).orElseThrow(() -> new IllegalStateException("官网角色服务暂不可用，请稍后再试"));
    }

    private Optional<InvitationApi> invitation() { return context.service("invitation", InvitationApi.class); }
    private Optional<BilibiliTripleApi> triple() { return context.service("bilibili-triple", BilibiliTripleApi.class); }
    private BilibiliTripleApi requireTriple() { return triple().filter(BilibiliTripleApi::enabled).orElseThrow(() -> new IllegalStateException("三连尚未开放")); }

    private static String compact(String uuid) { return uuid.replace("-", "").toLowerCase(java.util.Locale.ROOT); }
    private static String uuid(String value) {
        String compact = value == null ? "" : compact(value);
        if (!compact.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("玩家 UUID 无效");
        return compact;
    }
}

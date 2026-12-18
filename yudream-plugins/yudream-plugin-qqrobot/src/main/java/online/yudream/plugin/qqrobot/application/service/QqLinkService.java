package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 官网账号与 QQ 群成员身份的关联：官网发一次性验证码，玩家在已配置的群里发出，官网展示发码人昵称，
 * 玩家点「是我」后才真正关联。消息只做本地匹配；不论是否 @ 机器人、有没有「绑定」前缀都识别。
 *
 * <p>验证码与待确认状态只在内存里（不落库、不写日志），重启后玩家重新获取即可；
 * 同一个验证码也可以填在入群申请里（{@link #admit}）：审核通过才放行并直接关联，确认入群前不算在群内。
 * 关联结果由宿主保存，本类只落库「何时关联 / 是否已退群 / 最近一次用验证码证明在群内的时间」。</p>
 */
public final class QqLinkService {
    static final String MEMBERS = "qqrobot-member";
    static final long CODE_TTL = 10 * 60_000L;
    /** 用验证码证明在群内后，多久内允许在官网重新开通。 */
    static final long PRESENCE_TTL = 10 * 60_000L;
    static final int MAX_MISSES = 8;
    static final long MISS_WINDOW = 10 * 60_000L;
    private static final int MAX_CANDIDATES = 5;
    /** 提及标签、网址里的数字不算玩家输入的验证码。 */
    private static final Pattern NOISE = Pattern.compile("<[^<>]{1,300}>|https?://\\S+");
    /** 独立的 6 位数字：两侧不能再有数字 / 英文字母 / 下划线，也不能是用 - 或 . 连起来的更长号码。 */
    private static final Pattern CODE = Pattern.compile(
            "(?<![\\p{Nd}A-Za-z_@])(?<![\\p{Nd}][-.])[0-9]{6}(?![\\p{Nd}A-Za-z_])(?![-.]\\p{Nd})");

    /** 宿主的身份归属读写；bind 在身份已属于其他账号时抛异常，不会覆盖。 */
    public interface Accounts {
        Optional<Long> owner(PluginMessagingIdentity identity);
        List<PluginMessagingIdentity> identities(Long owner);
        void bind(Long owner, PluginMessagingIdentity identity);
    }

    /** 已配置、已启用的群。 */
    public interface Groups {
        boolean enabled(String groupId);
        boolean acceptsCode(String groupId);
        String name(String groupId);
        List<String> codeGroupNames();
    }

    private record Code(String value, long expiresAt) { }
    private record Claim(String id, PluginMessagingIdentity identity, String nickname, String group, long at, long expiresAt) { }

    private final PluginDocumentStore documents;
    private final Accounts accounts;
    private final Groups groups;
    private final Clock clock;
    private final java.util.function.Supplier<String> digits;
    private final Map<Long, Code> codes = new HashMap<>();
    private final Map<Long, Claim> claims = new HashMap<>();
    private final Map<Long, String> conflicts = new HashMap<>();
    private final Map<String, Deque<Long>> misses = new HashMap<>();

    public QqLinkService(PluginDocumentStore documents, Accounts accounts, Groups groups, Clock clock) {
        this(documents, accounts, groups, clock, randomDigits());
    }

    QqLinkService(PluginDocumentStore documents, Accounts accounts, Groups groups, Clock clock,
                  java.util.function.Supplier<String> digits) {
        this.documents = documents;
        this.accounts = accounts;
        this.groups = groups;
        this.clock = clock;
        this.digits = digits;
    }

    private static java.util.function.Supplier<String> randomDigits() {
        SecureRandom random = new SecureRandom();
        return () -> String.format("%06d", random.nextInt(1_000_000));
    }

    // ---------- 官网 ----------

    /** 每个账号同时只有一个有效码；重新获取会作废旧码和未确认的认领。 */
    public synchronized Map<String, Object> issue(Long owner) {
        purge();
        if (groups.codeGroupNames().isEmpty()) throw QqRobotException.unavailable("QQ 群关联暂未开放，请联系管理员");
        codes.remove(owner);
        claims.remove(owner);
        conflicts.remove(owner);
        String value = null;
        for (int attempt = 0; attempt < 200 && value == null; attempt++) {
            String next = digits.get();
            if (!guessable(next) && codes.values().stream().noneMatch(code -> code.value().equals(next))) value = next;
        }
        if (value == null) throw QqRobotException.unavailable("暂时无法生成验证码，请稍后重试");
        codes.put(owner, new Code(value, clock.millis() + CODE_TTL));
        return status(owner);
    }

    public synchronized Map<String, Object> status(Long owner) {
        purge();
        Map<String, Object> result = new LinkedHashMap<>();
        Code code = codes.get(owner);
        Claim claim = claims.get(owner);
        String conflict = conflicts.get(owner);
        result.put("state", claim != null ? "claimed" : code != null ? "waiting" : conflict != null ? "conflict" : "idle");
        result.put("serverTime", Instant.ofEpochMilli(clock.millis()).toString());
        if (code != null) {
            result.put("code", code.value());
            result.put("expiresAt", Instant.ofEpochMilli(code.expiresAt()).toString());
        }
        if (claim != null) {
            result.put("claim", Map.of("id", claim.id(), "nickname", claim.nickname(), "group", claim.group(),
                    "sentAt", Instant.ofEpochMilli(claim.at()).toString(),
                    "expiresAt", Instant.ofEpochMilli(claim.expiresAt()).toString()));
        }
        if (conflict != null && code == null && claim == null) result.put("message", conflict);
        List<Map<String, Object>> links = new ArrayList<>();
        for (var identity : present(owner)) {
            var member = member(identity);
            links.add(Map.of("group", groups.name(identity.groupOpenid()), "nickname", string(member.get("nickname")),
                    "linkedAt", time(member.get("linkedAt"))));
        }
        result.put("linked", !links.isEmpty());
        result.put("presence", presence(owner).name().toLowerCase(java.util.Locale.ROOT));
        result.put("links", links);
        result.put("groups", groups.codeGroupNames());
        long verified = verifiedAt(owner);
        result.put("inGroupUntil", verified == 0 ? "" : Instant.ofEpochMilli(verified + PRESENCE_TTL).toString());
        return result;
    }

    /** 玩家点「是我」：此时才写入关联。claimId 防止确认到刷新之后的另一个人。 */
    public synchronized Map<String, Object> confirm(Long owner, String claimId) {
        purge();
        Claim claim = claims.get(owner);
        if (claim == null || !claim.id().equals(claimId)) throw QqRobotException.conflict("确认已过期，请重新获取验证码");
        var current = owner(claim.identity());
        if (current.isPresent() && !current.get().equals(owner)) {
            claims.remove(owner);
            throw QqRobotException.conflict(TAKEN);
        }
        if (current.isEmpty()) {
            try {
                bind(owner, claim.identity());
            } catch (IllegalArgumentException | IllegalStateException error) {
                claims.remove(owner);
                throw QqRobotException.conflict("关联失败，该 QQ 可能已关联其他官网账号，请重新获取验证码或联系管理员");
            }
        }
        claims.remove(owner);
        verified(owner, claim.identity(), claim.nickname(), claim.at(), true);
        return status(owner);
    }

    public synchronized Map<String, Object> reject(Long owner, String claimId) {
        Claim claim = claims.get(owner);
        if (claim != null && claim.id().equals(claimId)) claims.remove(owner);
        return status(owner);
    }

    // ---------- 群消息 ----------

    private static final String TAKEN = "这个 QQ 在本群已关联其他官网账号，不能重复关联。如需更换请联系管理员。";

    /**
     * 处理一条群消息。命中有效码时返回要回的话；没有命中（含错误次数过多）一律返回空，调用方不得回应。
     * 返回值与日志都不含验证码。
     */
    public synchronized Optional<String> onGroupMessage(PluginMessagingIdentity identity, String nickname, String content, long sentAt) {
        if (codes.isEmpty() || identity == null || identity.groupOpenid() == null || !groups.acceptsCode(identity.groupOpenid())) {
            return Optional.empty();
        }
        var candidates = candidates(content);
        if (candidates.isEmpty()) return Optional.empty();
        purge();
        if (codes.isEmpty()) return Optional.empty();
        String key = key(identity);
        if (blocked(key)) return Optional.empty();
        Long owner = match(key, candidates);
        if (owner == null) return Optional.empty();
        long now = clock.millis();
        Optional<Long> current;
        try {
            current = owner(identity);
        } catch (RuntimeException error) {
            return Optional.of("官网账号暂时无法查询，请稍后再发一次验证码。");
        }
        codes.remove(owner);
        misses.remove(key);
        long at = Math.min(sentAt, now);
        if (current.isPresent() && current.get().equals(owner)) {
            rebind(owner, identity);
            verified(owner, identity, nickname, at, false);
            return Optional.of("已确认你在群内，请在 10 分钟内回到官网继续操作。");
        }
        if (current.isPresent()) {
            conflicts.put(owner, TAKEN);
            return Optional.of(TAKEN);
        }
        claims.put(owner, new Claim(UUID.randomUUID().toString(), identity, clean(nickname), groups.name(identity.groupOpenid()),
                at, now + CODE_TTL));
        return Optional.of("已收到验证码，请回到官网核对昵称并点「是我」完成关联。");
    }

    /** 验证码对应的官网账号；都不对时记入该成员的错误次数并返回 null。 */
    private Long match(String key, List<String> candidates) {
        for (String candidate : candidates) {
            for (var row : codes.entrySet()) {
                if (MessageDigest.isEqual(row.getValue().value().getBytes(StandardCharsets.US_ASCII),
                        candidate.getBytes(StandardCharsets.US_ASCII))) return row.getKey();
            }
        }
        var row = misses.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        for (int index = 0; index < candidates.size(); index++) row.addLast(clock.millis());
        return null;
    }

    // ---------- 入群申请 ----------

    /** APPROVE 放行；REJECT 拒绝并给出原因；IGNORED 该群未在本插件启用，不处理。 */
    public enum JoinOutcome { APPROVE, REJECT, IGNORED }
    public record JoinDecision(JoinOutcome outcome, String reason) { }

    static final String JOIN_NO_CODE = "请先在官网通过审核，再把官网的6位验证码填进入群申请";
    static final String JOIN_WRONG_CODE = "验证码不对或已过期，请到官网重新获取后再申请";
    static final String JOIN_BLOCKED = "验证码错误次数过多，请10分钟后再申请";
    static final String JOIN_TAKEN = "这个QQ已关联其他官网账号，请联系管理员";
    static final String JOIN_OTHER_QQ = "该官网账号已关联本群另一个QQ，请联系管理员";

    /**
     * 核对一次入群申请。已关联且审核通过的成员直接放行；其余人须填对官网验证码，且该官网账号审核通过。
     * 放行的同时写入关联，但标为「待入群」，收到入群事件或首次发言后才算在群内。
     *
     * @param refusal 官网账号不能放行的原因，可以放行时为空；暂时查不到时抛异常，由调用方重试，绝不放行
     */
    public synchronized JoinDecision admit(PluginMessagingIdentity identity, String nickname, List<String> answers, long appliedAt,
                                           java.util.function.Function<Long, Optional<String>> refusal) {
        if (!WebsiteGameBinding.usable(identity) || !groups.enabled(identity.groupOpenid())) return new JoinDecision(JoinOutcome.IGNORED, "");
        purge();
        var current = owner(identity);
        if (current.isPresent()) {
            var reason = refusal.apply(current.get());
            if (reason.isPresent()) return reject(reason.get());
            pendingJoin(current.get(), identity, nickname, appliedAt);
            return new JoinDecision(JoinOutcome.APPROVE, "");
        }
        String key = key(identity);
        if (blocked(key)) return reject(JOIN_BLOCKED);
        var candidates = candidates(answers == null ? "" : String.join("\n", answers));
        if (candidates.isEmpty()) return reject(JOIN_NO_CODE);
        Long owner = match(key, candidates);
        if (owner == null) return reject(JOIN_WRONG_CODE);
        var reason = refusal.apply(owner);
        if (reason.isPresent()) return reject(reason.get());
        // 同一个群里一个官网账号只对应一个 QQ：防止把验证码交给别人一起进群
        if (linkedIdentities(owner, false).stream().anyMatch(other -> other.protocol().equals(identity.protocol())
                && string(other.groupOpenid()).equals(string(identity.groupOpenid())))) return reject(JOIN_OTHER_QQ);
        var before = documents.findById(MEMBERS, key);
        pendingJoin(owner, identity, nickname, appliedAt); // 先记「待入群」再写归属，写到一半也不会被当成已在群内
        try {
            bind(owner, identity);
        } catch (RuntimeException error) {
            before.ifPresentOrElse(row -> documents.save(MEMBERS, key, row), () -> documents.delete(MEMBERS, key));
            if (error instanceof IllegalArgumentException || error instanceof IllegalStateException) {
                if (owner(identity).filter(value -> !value.equals(owner)).isPresent()) return reject(JOIN_TAKEN);
            }
            throw error;
        }
        codes.remove(owner);
        claims.remove(owner);
        conflicts.remove(owner);
        misses.remove(key);
        return new JoinDecision(JoinOutcome.APPROVE, "");
    }

    private static JoinDecision reject(String reason) {
        return new JoinDecision(JoinOutcome.REJECT, reason);
    }

    /** 正在申请入群的人此刻不在群内；早于最近一次在群内证明的旧申请（重复投递）不改状态。 */
    private void pendingJoin(Long owner, PluginMessagingIdentity identity, String nickname, long appliedAt) {
        var member = new LinkedHashMap<>(member(identity));
        long seen = Math.max(number(member.get("joinedAt")), number(member.get("verifiedAt")));
        if (!absent(member) && seen >= appliedAt) return;
        member.put("owner", owner.toString());
        if (!clean(nickname).isBlank()) member.put("nickname", clean(nickname));
        member.putIfAbsent("nickname", "");
        member.put("pendingJoin", true);
        member.put("pendingAt", appliedAt);
        member.put("verifiedAt", 0L);
        if (number(member.get("linkedAt")) == 0) member.put("linkedAt", clock.millis());
        save(identity, member);
    }

    /** 消息里出现的独立 6 位数字；全角数字按半角处理。 */
    static List<String> candidates(String content) {
        if (content == null || content.length() < 6) return List.of();
        String text = NOISE.matcher(Normalizer.normalize(content, Normalizer.Form.NFKC)).replaceAll(" ");
        var found = new LinkedHashSet<String>();
        var matcher = CODE.matcher(text);
        while (matcher.find() && found.size() < MAX_CANDIDATES) found.add(matcher.group());
        return List.copyOf(found);
    }

    /** 平时聊天容易撞上的数字不发：重复 / 连号 / 日期。 */
    static boolean guessable(String code) {
        if (!code.matches("[0-9]{6}") || code.chars().distinct().count() <= 2) return true;
        if ("01234567890".contains(code) || "09876543210".contains(code)) return true;
        return code.matches("(19|20)[0-9]{2}(0[1-9]|1[0-2])|[0-9]{2}(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])");
    }

    private boolean blocked(String key) {
        var row = misses.get(key);
        return row != null && row.size() >= MAX_MISSES;
    }

    private void purge() {
        long now = clock.millis();
        codes.values().removeIf(code -> code.expiresAt() <= now);
        claims.values().removeIf(claim -> claim.expiresAt() <= now);
        misses.values().removeIf(row -> {
            while (!row.isEmpty() && row.peekFirst() <= now - MISS_WINDOW) row.removeFirst();
            return row.isEmpty();
        });
        if (conflicts.size() > 1000) conflicts.clear();
    }

    // ---------- 归属 ----------

    /**
     * 群身份属于哪个官网账号。宿主对每个官方连接只保留一个群身份（关联第二个群会删掉第一个），
     * 因此宿主查不到时再看本插件确认过的关联，否则多群玩家会被误停用，旧群身份也可能被别人关联走。
     */
    public Optional<Long> owner(PluginMessagingIdentity identity) {
        var current = accounts.owner(identity);
        if (current.isPresent() || !"official".equals(identity.protocol())) return current;
        var member = member(identity);
        long owner = number(member.get("owner"));
        return owner > 0 && number(member.get("linkedAt")) > 0 && onConnection(accounts.identities(owner), identity)
                ? Optional.of(owner) : Optional.empty();
    }

    /** 宿主里该账号在同一机器人连接上仍有群身份；管理员解除后，本插件记下的其他群也随之失效。 */
    private static boolean onConnection(List<PluginMessagingIdentity> identities, PluginMessagingIdentity identity) {
        return identities.stream().anyMatch(row -> "official".equals(row.protocol())
                && string(row.connectionId()).equals(string(identity.connectionId())));
    }

    /** 写入宿主前先记下已有的官方群身份，避免被宿主合并掉之后无从查起。 */
    private void bind(Long owner, PluginMessagingIdentity identity) {
        for (var existing : accounts.identities(owner)) {
            if (!"official".equals(existing.protocol()) || !WebsiteGameBinding.usable(existing)) continue;
            var member = new LinkedHashMap<>(member(existing));
            if (number(member.get("linkedAt")) > 0) continue;
            member.put("owner", owner.toString());
            member.put("linkedAt", clock.millis());
            save(existing, member);
        }
        accounts.bind(owner, identity);
    }

    /** 在另一个已关联的群里重新验证：让宿主（群内指令）改认这个群的身份；失败不影响在群确认。 */
    private void rebind(Long owner, PluginMessagingIdentity identity) {
        if (accounts.owner(identity).isPresent()) return;
        try {
            bind(owner, identity);
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            // 归属已由本插件记录确认
        }
    }

    // ---------- 在群状态 ----------

    /** 退群：此后该身份不再算在群内，直到重新入群、发言或再发验证码。 */
    public synchronized void left(PluginMessagingIdentity identity, long at) {
        var member = new LinkedHashMap<>(member(identity));
        if (number(member.get("leftAt")) >= at) return; // 同一退群事件重复投递
        member.put("left", true);
        member.put("pendingJoin", false);
        member.put("leftAt", at);
        member.put("verifiedAt", 0L);
        save(identity, member);
    }

    /** 退群或申请入群之后又在群里出现（入群事件、发言），此刻就算在群内。迟到的旧消息不算。 */
    public synchronized boolean back(PluginMessagingIdentity identity, long at) {
        var member = member(identity);
        if (!absent(member)) return false;
        if (at < number(member.get("leftAt")) || at / 1000 < number(member.get("pendingAt")) / 1000) return false;
        var next = new LinkedHashMap<>(member);
        next.put("left", false);
        next.put("pendingJoin", false);
        next.put("joinedAt", at);
        // 刚通过申请核对并确认入群，等同于发过验证码；没有经过核对的回群仍须发码才能在官网重新开通
        if (Boolean.TRUE.equals(member.get("pendingJoin"))) next.put("verifiedAt", at);
        save(identity, next);
        return true;
    }

    private static boolean absent(Map<String, Object> member) {
        return Boolean.TRUE.equals(member.get("left")) || Boolean.TRUE.equals(member.get("pendingJoin"));
    }

    /** IN 在群内；LEAVING 退群未满 10 分钟；PENDING 申请已通过、尚未确认入群；OUT 关联过但不在已启用的群；NEVER 从未关联。 */
    public enum Presence { IN, LEAVING, PENDING, OUT, NEVER }

    public Presence presence(Long owner) {
        var all = linkedIdentities(owner, true);
        if (all.isEmpty()) return Presence.NEVER;
        boolean leaving = false;
        boolean pending = false;
        for (var identity : all) {
            if (!groups.enabled(identity.groupOpenid())) continue;
            var member = member(identity);
            if (!absent(member)) return Presence.IN;
            leaving |= number(member.get("leftAt")) > clock.millis() - GroupLeaveService.WAIT;
            pending |= Boolean.TRUE.equals(member.get("pendingJoin"));
        }
        return leaving ? Presence.LEAVING : pending ? Presence.PENDING : Presence.OUT;
    }

    /** 该账号是否有在群内的已关联群身份。官方群身份只来自真实群事件；QQ 号身份须经验证码确认。 */
    public boolean linked(Long owner) {
        return !present(owner).isEmpty();
    }

    /** 除 except 外，该账号是否还在另一个已启用的群。 */
    public boolean presentElsewhere(Long owner, PluginMessagingIdentity except) {
        String key = key(except);
        return present(owner).stream().anyMatch(identity -> !key(identity).equals(key));
    }

    /** 最近 10 分钟内用验证码证明过在群内，且之后没有退群。 */
    public boolean recentlyVerified(Long owner) {
        return verifiedAt(owner) > 0;
    }

    private long verifiedAt(Long owner) {
        long latest = 0;
        for (var identity : present(owner)) latest = Math.max(latest, number(member(identity).get("verifiedAt")));
        return latest > clock.millis() - PRESENCE_TTL ? latest : 0;
    }

    private List<PluginMessagingIdentity> present(Long owner) {
        return linkedIdentities(owner, false).stream().filter(identity -> !absent(member(identity))).toList();
    }

    /** 该账号关联过的群身份，含已退群、待入群的；anyGroup 为 false 时只看已启用的群。 */
    private List<PluginMessagingIdentity> linkedIdentities(Long owner, boolean anyGroup) {
        List<PluginMessagingIdentity> result = new ArrayList<>();
        var identities = accounts.identities(owner);
        var seen = new java.util.HashSet<String>();
        for (var identity : identities) {
            if (!WebsiteGameBinding.usable(identity)) continue;
            if ("official".equals(identity.protocol())) {
                seen.add(key(identity));
                if (anyGroup || groups.enabled(identity.groupOpenid())) result.add(identity);
                continue;
            }
            // QQ 号身份不带群信息（也可能只是资料里自己填的），只认验证码确认时记下的群。
            for (var row : documents.findByField(MEMBERS, "identity", identity.identity(), 1, 100)) {
                String group = string(row.get("groupOpenid"));
                if (identity.protocol().equals(row.get("protocol")) && number(row.get("linkedAt")) > 0
                        && (anyGroup || groups.enabled(group))) {
                    result.add(new PluginMessagingIdentity(identity.protocol(), identity.identityType(), identity.identity(),
                            identity.appId(), group, identity.connectionId()));
                }
            }
        }
        for (var row : documents.findByField(MEMBERS, "owner", owner.toString(), 1, 100)) {
            if (!"official".equals(row.get("protocol")) || number(row.get("linkedAt")) == 0
                    || !anyGroup && !groups.enabled(string(row.get("groupOpenid")))) continue;
            var identity = new PluginMessagingIdentity("official", string(row.get("identityType")), string(row.get("identity")),
                    string(row.get("appId")), string(row.get("groupOpenid")), string(row.get("connectionId")));
            if (onConnection(identities, identity) && seen.add(key(identity))) result.add(identity);
        }
        return result;
    }

    private void verified(Long owner, PluginMessagingIdentity identity, String nickname, long at, boolean linkedNow) {
        var member = new LinkedHashMap<>(member(identity));
        member.put("owner", owner.toString());
        member.put("nickname", clean(nickname));
        member.put("left", false);
        member.put("pendingJoin", false);
        member.put("verifiedAt", at);
        if (linkedNow || number(member.get("linkedAt")) == 0) member.put("linkedAt", clock.millis());
        save(identity, member);
    }

    private Map<String, Object> member(PluginMessagingIdentity identity) {
        return documents.findById(MEMBERS, key(identity)).orElse(Map.of());
    }

    private void save(PluginMessagingIdentity identity, Map<String, Object> member) {
        member.put("id", key(identity));
        member.put("protocol", identity.protocol());
        member.put("identity", identity.identity());
        member.put("identityType", string(identity.identityType()));
        member.put("appId", string(identity.appId()));
        member.put("groupOpenid", string(identity.groupOpenid()));
        member.put("connectionId", string(identity.connectionId()));
        documents.save(MEMBERS, key(identity), member);
    }

    /** 同一连接、同一群里的同一个成员；QQ 号在各连接间通用，不区分连接。 */
    static String key(PluginMessagingIdentity identity) {
        String raw = String.join("\n", identity.protocol(), "official".equals(identity.protocol()) ? string(identity.connectionId()) : "",
                string(identity.groupOpenid()), identity.identity());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8))).substring(0, 40);
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String clean(String nickname) {
        String text = nickname == null ? "" : nickname.replaceAll("[\\p{Cntrl}\\p{Cf}]", "").strip();
        return text.codePointCount(0, text.length()) <= 32 ? text : text.substring(0, text.offsetByCodePoints(0, 32)) + "…";
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    static long number(Object value) {
        if (value instanceof Number number) return number.longValue();
        try {
            return value == null ? 0 : Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException error) {
            return 0;
        }
    }

    private static String time(Object value) {
        return number(value) == 0 ? "" : Instant.ofEpochMilli(number(value)).toString();
    }
}

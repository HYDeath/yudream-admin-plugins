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
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * 官网账号与 QQ 群成员身份的关联：官网给每个账号一个 6 位验证码，玩家填进入群申请（{@link #admit}），
 * 或在已配置的群里 @ 机器人 / 带「绑定」发出（{@link #onGroupMessage}），填对即关联，不再需要回官网确认。
 *
 * <p>验证码落库、重启后仍有效，用过或玩家换码即作废，{@link #CODE_IDLE} 内没有在官网看过也作废；不写日志、不进回复。
 * 6 位数仍可能被连续猜测，所以按成员和按群限制错误次数；填对后的 {@link #UNDO_TTL} 内玩家可在官网解除这条关联，
 * 这段时间关联只记在本插件（{@code hostPending}），到期才写进宿主的身份表 —— 宿主没有解除接口。</p>
 */
public final class QqLinkService {
    static final String MEMBERS = "qqrobot-member";
    static final String CODES = "qqrobot-link-code";
    /** 官网不再查看验证码多久后作废；有效码越少越难猜中。 */
    static final long CODE_IDLE = 14 * 24 * 3600_000L;
    /** 查看时间最多每天写一次库。 */
    private static final long SEEN_STEP = 24 * 3600_000L;
    static final long UNDO_TTL = 24 * 3600_000L;
    /** 用验证码证明在群内后，多久内允许在官网重新开通。 */
    static final long PRESENCE_TTL = 10 * 60_000L;
    static final int MAX_MISSES = 5;
    static final int GROUP_MAX_MISSES = 30;
    static final long MISS_WINDOW = 24 * 3600_000L;
    /** 提及标签、网址里的数字不算玩家输入的验证码。 */
    private static final Pattern NOISE = Pattern.compile("<[^<>]{1,300}>|https?://\\S+");
    /** 独立的 6 位数字：两侧不能再有数字 / 英文字母 / 下划线，也不能是用 - 或 . 连起来的更长号码。 */
    private static final Pattern CODE = Pattern.compile(
            "(?<![\\p{Nd}A-Za-z_@])(?<![\\p{Nd}][-.:/])[0-9]{6}(?![\\p{Nd}A-Za-z_])(?![-.:/]\\p{Nd})");
    /** 群消息去掉验证码后只能剩这些字，避免把「绑定要 1500 块」当成验证码。 */
    private static final Pattern FILLER = Pattern.compile("@\\S+|站点|绑定|官网|入群|关联|账号|验证码|我的|你好|谢谢|是|码|[\\s\\p{P}\\p{S}]");

    /** 宿主的身份归属读写；bind 在身份已属于其他账号时抛异常，不会覆盖。 */
    public interface Accounts {
        Optional<Long> owner(PluginMessagingIdentity identity);
        List<PluginMessagingIdentity> identities(Long owner);
        void bind(Long owner, PluginMessagingIdentity identity);
    }

    /** 官网展示的入群方式；number / link 由管理员在群设置里填写，可为空。 */
    public record JoinInfo(String name, String number, String link) { }

    /** 已配置、已启用的群。 */
    public interface Groups {
        boolean enabled(String groupId);
        boolean acceptsCode(String groupId);
        String name(String groupId);
        List<JoinInfo> codeGroups();
    }

    private record Code(String value, long createdAt, long seenAt) { }

    private final PluginDocumentStore documents;
    private final Accounts accounts;
    private final Groups groups;
    private final Function<Long, Optional<String>> refusal;
    private final Clock clock;
    private final java.util.function.Supplier<String> digits;
    private final Map<Long, Code> codes = new HashMap<>();
    private final Map<Long, String> conflicts = new HashMap<>();
    private final Map<String, Deque<Long>> misses = new HashMap<>();
    private final LegacyMembers legacy;
    private Predicate<String> reserved = code -> false;
    private java.util.function.Consumer<String> undone = nickname -> { };
    private Function<String, Optional<Long>> unionOwner = union -> Optional.empty();

    /**
     * @param refusal 官网账号不能关联 / 入群的原因，可以时为空；暂时查不到时抛异常，绝不放行
     */
    public QqLinkService(PluginDocumentStore documents, Accounts accounts, Groups groups,
                         Function<Long, Optional<String>> refusal, Clock clock) {
        this(documents, accounts, groups, refusal, clock, randomDigits());
    }

    QqLinkService(PluginDocumentStore documents, Accounts accounts, Groups groups, Function<Long, Optional<String>> refusal,
                  Clock clock, java.util.function.Supplier<String> digits) {
        this.documents = documents;
        this.accounts = accounts;
        this.groups = groups;
        this.refusal = refusal;
        this.clock = clock;
        this.digits = digits;
        this.legacy = new LegacyMembers(documents);
        for (int page = 1; ; page++) {
            var rows = documents.findAll(CODES, page, 500);
            for (var row : rows) {
                long owner = number(row.get("owner"));
                String value = string(row.get("code"));
                // 旧版发过 4 位码：不再认，玩家下次打开页面会拿到 6 位码
                if (owner > 0 && value.matches("[0-9]{6}")) {
                    codes.put(owner, new Code(value, number(row.get("createdAt")), number(row.get("seenAt"))));
                }
            }
            if (rows.size() < 500) break;
        }
    }

    /** 正在使用的游戏绑定码也可能是 6 位：发码时避开，群里收到时让游戏绑定处理。 */
    public void attachReserved(Predicate<String> reserved) {
        this.reserved = reserved;
    }

    /** 按 unionid 查用同一个 QQ 登录过的官网账号。 */
    public void attachUnionOwner(Function<String, Optional<Long>> unionOwner) {
        this.unionOwner = unionOwner;
    }

    public Optional<Long> unionOwner(String union) {
        return union == null || union.isBlank() ? Optional.empty() : unionOwner.apply(union);
    }

    /** 玩家在官网否认一条新关联时通知管理员（对方可能已经凭它进群）。 */
    public void onUndone(java.util.function.Consumer<String> undone) {
        this.undone = undone;
    }

    private static java.util.function.Supplier<String> randomDigits() {
        SecureRandom random = new SecureRandom();
        return () -> String.format("%06d", random.nextInt(1_000_000));
    }

    // ---------- 官网 ----------

    /** 每个账号同时只有一个码；没有要求换码时一直返回同一个。 */
    public synchronized Map<String, Object> issue(Long owner, boolean renew) {
        purge();
        if (groups.codeGroups().isEmpty()) throw QqRobotException.unavailable("QQ 群关联暂未开放，请联系管理员");
        Optional<String> refused;
        try {
            refused = refusal.apply(owner);
        } catch (RuntimeException error) {
            throw QqRobotException.unavailable("官网账号暂时无法查询，请稍后重试");
        }
        if (refused.isPresent()) throw QqRobotException.conflict(refused.get());
        conflicts.remove(owner);
        if (renew || !codes.containsKey(owner)) {
            String value = null;
            for (int attempt = 0; attempt < 500 && value == null; attempt++) {
                String next = digits.get();
                if (!guessable(next) && !activeCode(next) && !reserved.test(next)) value = next;
            }
            if (value == null) throw QqRobotException.unavailable("暂时无法生成验证码，请稍后重试");
            store(owner, new Code(value, clock.millis(), clock.millis()));
        }
        return status(owner);
    }

    private void store(Long owner, Code code) {
        documents.save(CODES, owner.toString(), Map.of("owner", owner.toString(), "code", code.value(),
                "createdAt", code.createdAt(), "seenAt", code.seenAt()));
        codes.put(owner, code);
    }

    private void drop(Long owner) {
        documents.delete(CODES, owner.toString());
        codes.remove(owner);
    }

    /** 该数字是否是某个账号正在使用的验证码（游戏绑定码生成时避开）。 */
    public synchronized boolean activeCode(String value) {
        return codes.values().stream().anyMatch(code -> code.value().equals(value));
    }

    public synchronized Map<String, Object> status(Long owner) {
        purge();
        Map<String, Object> result = new LinkedHashMap<>();
        Code code = codes.get(owner);
        String conflict = conflicts.get(owner);
        result.put("state", code != null ? "waiting" : conflict != null ? "conflict" : "idle");
        result.put("serverTime", Instant.ofEpochMilli(clock.millis()).toString());
        if (code != null) {
            if (clock.millis() - code.seenAt() >= SEEN_STEP) {
                code = new Code(code.value(), code.createdAt(), clock.millis());
                store(owner, code);
            }
            result.put("code", code.value());
            result.put("expiresAt", Instant.ofEpochMilli(code.seenAt() + CODE_IDLE).toString());
        }
        if (conflict != null) result.put("message", conflict);
        List<Map<String, Object>> links = new ArrayList<>();
        for (var identity : linkedIdentities(owner, false)) {
            var member = member(identity);
            boolean undo = undoable(member);
            if (absent(member) && !undo) continue;
            links.add(Map.of("id", key(identity), "group", groups.name(identity.groupOpenid()), "nickname", string(member.get("nickname")),
                    "linkedAt", time(member.get("linkedAt")), "inGroup", !absent(member),
                    "undoUntil", undo ? time(member.get("undoUntil")) : ""));
        }
        result.put("linked", linked(owner));
        result.put("legacy", switch (legacyState(owner)) { case IN -> "in"; case GONE -> "gone"; case NONE -> ""; });
        result.put("presence", presence(owner).name().toLowerCase(java.util.Locale.ROOT));
        result.put("links", links);
        var open = groups.codeGroups();
        result.put("groups", open.stream().map(JoinInfo::name).distinct().toList());
        Optional<String> refused;
        try {
            refused = refusal.apply(owner);
        } catch (RuntimeException error) {
            refused = Optional.of("暂时无法核对官网审核状态，请稍后刷新。");
        }
        result.put("approved", refused.isEmpty());
        result.put("notice", refused.orElse(""));
        // 群号与入群链接在审核通过后才给
        result.put("joinGroups", refused.isPresent() ? List.of() : open.stream()
                .map(group -> Map.of("name", group.name(), "number", group.number(), "link", group.link())).toList());
        long verified = verifiedAt(owner);
        result.put("inGroupUntil", verified == 0 ? "" : Instant.ofEpochMilli(verified + PRESENCE_TTL).toString());
        result.put("reopenReady", provenInGroup(owner));
        return result;
    }

    /** 「不是我，解除」：只撤销刚用验证码建立、还在可解除时间内的这一条关联。 */
    public synchronized Map<String, Object> undo(Long owner, String linkId) {
        var row = linkId == null || linkId.isBlank() ? Optional.<Map<String, Object>>empty() : documents.findById(MEMBERS, linkId);
        if (row.isEmpty() || number(row.get().get("owner")) != owner || !undoable(row.get())) {
            throw QqRobotException.conflict("这条关联已超过可自行解除的时间，请联系管理员处理");
        }
        var member = new LinkedHashMap<>(row.get());
        member.remove("owner");
        member.put("linkedAt", 0L);
        member.put("verifiedAt", 0L);
        member.put("hostPending", false);
        member.put("undoUntil", 0L);
        member.put("undoneAt", clock.millis());
        documents.save(MEMBERS, linkId, member);
        undone.accept(string(member.get("nickname")));
        return status(owner);
    }

    private boolean undoable(Map<String, Object> member) {
        return Boolean.TRUE.equals(member.get("hostPending")) && number(member.get("undoUntil")) > clock.millis();
    }

    // ---------- 群消息 ----------

    private static final String TAKEN = "这个 QQ 在本群已关联其他官网账号，不能重复关联。如需更换请联系管理员。";
    private static final String OTHER_QQ = "这个官网账号在本群已关联另一个 QQ，不能重复关联。如需更换请联系管理员。";
    private static final String WRONG = "验证码不对或已失效，请到官网查看你的 6 位验证码。";

    /**
     * 处理一条群消息，返回要回的话；不是在提交验证码，或错误次数过多时返回空。返回值与日志都不含验证码。
     *
     * @param mentioned 是否 @ 了机器人；没有 @ 时必须带「绑定」
     */
    public synchronized Optional<String> onGroupMessage(PluginMessagingIdentity identity, String nickname, String content,
                                                        long sentAt, boolean mentioned) {
        if (identity == null || identity.groupOpenid() == null || !groups.acceptsCode(identity.groupOpenid())) return Optional.empty();
        var submitted = submitted(content, mentioned);
        if (submitted.isEmpty() || reserved.test(submitted.get())) return Optional.empty();
        purge();
        if (blocked(identity) != null) return Optional.empty();
        Long owner = match(identity, submitted.get());
        if (owner == null) return Optional.of(WRONG);
        long now = clock.millis();
        Optional<Long> current;
        Optional<String> refused;
        try {
            current = owner(identity);
            refused = refusal.apply(owner);
        } catch (RuntimeException error) {
            return Optional.of("官网账号暂时无法查询，请稍后再发一次验证码。");
        }
        if (refused.isPresent()) return Optional.of(refused.get() + "。");
        long at = Math.min(sentAt, now);
        if (current.isPresent() && !current.get().equals(owner)) {
            drop(owner);
            conflicts.put(owner, TAKEN);
            return Optional.of(TAKEN);
        }
        if (current.isPresent()) {
            rebind(owner, identity);
            verified(owner, identity, nickname, at);
            accepted(owner, identity);
            return Optional.of("已确认你在群内，请在 10 分钟内回到官网继续操作。");
        }
        if (sameGroup(owner, identity)) {
            drop(owner);
            conflicts.put(owner, OTHER_QQ);
            return Optional.of(OTHER_QQ);
        }
        try {
            link(owner, identity, nickname, "code", Map.of("left", false, "pendingJoin", false, "verifiedAt", at));
        } catch (IllegalArgumentException | IllegalStateException error) {
            return Optional.of("关联失败，该 QQ 可能已关联其他官网账号，请联系管理员。");
        }
        accepted(owner, identity);
        String name = clean(nickname).replaceAll("[<>@\\[\\]]", "");
        return Optional.of("已关联官网账号" + (name.isBlank() ? "" : "，QQ 昵称「" + name + "」") + "。如果不是你本人操作，可在 24 小时内到官网解除。");
    }

    /**
     * 已在群内的成员（发言时或一次性核对名单时），凭事件里的 union_openid 认出本人并直接关联，不回消息。
     * 玩家否认过的关联不再自动建立；审核没过、同群已有另一个 QQ 或查询出错时什么都不做。
     */
    public synchronized boolean recognize(PluginMessagingIdentity identity, String nickname, String union, long sentAt) {
        return union != null && !union.isBlank() && recognizeAs(identity, nickname, () -> unionOwner(union), "union", sentAt);
    }

    /** 还没认出、或验证码关联后还在等待，并且所在群允许关联、本人没有解除过：值得再认一次。 */
    public synchronized boolean recognizable(PluginMessagingIdentity identity) {
        if (identity == null || !"official".equals(identity.protocol()) || !groups.acceptsCode(identity.groupOpenid())
                || number(member(identity).get("undoneAt")) > 0) return false;
        return owner(identity).isEmpty() || Boolean.TRUE.equals(member(identity).get("hostPending"));
    }

    /** 已用验证码关联，但还在「不是我，解除」的等待时间内，群里的指令暂时不能用。 */
    public synchronized boolean waiting(PluginMessagingIdentity identity) {
        return identity != null && "official".equals(identity.protocol()) && owner(identity).isPresent()
                && Boolean.TRUE.equals(member(identity).get("hostPending"));
    }

    /** 由 {@link QqWitness} 证明了 QQ 号的成员：迁移来的老玩家里恰好一个官网账号登记着这个 QQ 时关联，规则同 {@link #recognize}。 */
    public synchronized boolean recognizeQq(PluginMessagingIdentity identity, String nickname, String qq, long sentAt) {
        return recognizeAs(identity, nickname, () -> {
            // 已经用验证码指明了账号时，只要该账号登记的就是这个 QQ 即可，不要求这个 QQ 只有一个账号
            var chosen = owner(identity).filter(current -> legacy.registered(current, qq));
            return chosen.isPresent() ? chosen : legacy.owner(qq);
        }, "witness", sentAt);
    }

    /** 已经证明是同一个 QQ，不需要「不是我，解除」的等待时间：立刻写进宿主，群里的指令马上可用。验证码关联过、还在等待的也一并生效。 */
    private boolean recognizeAs(PluginMessagingIdentity identity, String nickname,
                                java.util.function.Supplier<Optional<Long>> found, String by, long sentAt) {
        if (identity == null || !"official".equals(identity.protocol()) || !groups.acceptsCode(identity.groupOpenid())
                || number(member(identity).get("undoneAt")) > 0) return false;
        try {
            var current = owner(identity);
            if (current.isPresent() && !Boolean.TRUE.equals(member(identity).get("hostPending"))) return false;
            var owner = found.get();
            if (owner.isEmpty()) return false;
            if (current.isPresent()) {
                if (!current.get().equals(owner.get())) return false;
            } else {
                if (refusal.apply(owner.get()).isPresent() || sameGroup(owner.get(), identity)) return false;
                link(owner.get(), identity, nickname, by, Map.of("left", false, "pendingJoin", false, "verifiedAt", Math.min(sentAt, clock.millis())));
                accepted(owner.get(), identity);
            }
            var member = new LinkedHashMap<>(member(identity));
            member.put("undoUntil", 0L);
            member.put("promoteAfter", 0L);
            promote(member);
            return true;
        } catch (RuntimeException error) {
            System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "自动认人未完成: {0}", error.getClass().getSimpleName());
            return false;
        }
    }

    /** 群消息里提交的验证码：@ 机器人或带「绑定」，且除验证码外没有别的内容。 */
    static Optional<String> submitted(String content, boolean mentioned) {
        if (content == null || content.length() > 400) return Optional.empty();
        String text = NOISE.matcher(Normalizer.normalize(content, Normalizer.Form.NFKC)).replaceAll(" ");
        if (!mentioned && !text.contains("绑定")) return Optional.empty();
        var found = candidates(text);
        if (found.size() != 1) return Optional.empty();
        String rest = FILLER.matcher(CODE.matcher(text).replaceAll(" ")).replaceAll("");
        return rest.isBlank() ? Optional.of(found.getFirst()) : Optional.empty();
    }

    /** 验证码对应的官网账号；不对时记入该成员和该群的错误次数并返回 null。 */
    private Long match(PluginMessagingIdentity identity, String candidate) {
        for (var row : codes.entrySet()) {
            if (MessageDigest.isEqual(row.getValue().value().getBytes(StandardCharsets.US_ASCII),
                    candidate.getBytes(StandardCharsets.US_ASCII))) return row.getKey();
        }
        for (String key : List.of(key(identity), groupKey(identity))) {
            misses.computeIfAbsent(key, ignored -> new ArrayDeque<>()).addLast(clock.millis());
        }
        return null;
    }

    private void accepted(Long owner, PluginMessagingIdentity identity) {
        drop(owner);
        conflicts.remove(owner);
        misses.remove(key(identity));
    }

    /** 同一个群里一个官网账号只对应一个 QQ：防止把验证码交给别人一起进群，也不覆盖已有关联。 */
    private boolean sameGroup(Long owner, PluginMessagingIdentity identity) {
        return linkedIdentities(owner, false).stream().anyMatch(other -> other.protocol().equals(identity.protocol())
                && string(other.groupOpenid()).equals(string(identity.groupOpenid())) && !key(other).equals(key(identity)));
    }

    /**
     * 写入一条新关联。官方群身份先只记在本插件，可解除时间过后由 {@link #tick} 写进宿主；
     * QQ 号身份照旧直接写宿主，不提供自行解除。
     */
    private void link(Long owner, PluginMessagingIdentity identity, String nickname, String by, Map<String, Object> presence) {
        long now = clock.millis();
        boolean official = "official".equals(identity.protocol());
        var before = documents.findById(MEMBERS, key(identity));
        var member = new LinkedHashMap<>(member(identity));
        member.put("owner", owner.toString());
        if (!clean(nickname).isBlank()) member.put("nickname", clean(nickname));
        member.putIfAbsent("nickname", "");
        member.putAll(presence);
        member.put("linkedAt", now);
        member.put("linkedBy", by);
        member.put("hostPending", official);
        member.put("undoUntil", official ? now + UNDO_TTL : 0L);
        save(identity, member);
        if (official) return;
        try {
            bind(owner, identity);
        } catch (RuntimeException error) {
            before.ifPresentOrElse(row -> documents.save(MEMBERS, key(identity), row), () -> documents.delete(MEMBERS, key(identity)));
            throw error;
        }
    }

    /** 可解除时间已过的关联写进宿主；身份在此期间已被宿主判给别的账号时以宿主为准。 */
    public synchronized void tick() {
        long now = clock.millis();
        for (var row : documents.findByField(MEMBERS, "hostPending", true, 1, 500)) {
            if (number(row.get("undoUntil")) > now || number(row.get("promoteAfter")) > now) continue;
            promote(row);
        }
    }

    private void promote(Map<String, Object> row) {
        long owner = number(row.get("owner"));
        var identity = identity(row);
        var member = new LinkedHashMap<>(row);
        try {
            var current = accounts.owner(identity);
            if (current.isPresent() && current.get() != owner) {
                member.remove("owner");
                member.put("linkedAt", 0L);
            } else {
                bind(owner, identity);
            }
            member.put("hostPending", false);
        } catch (RuntimeException error) {
            member.put("promoteAfter", clock.millis() + 3600_000L); // 关联照常有效，一小时后再写
            System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "QQ 关联暂未写入宿主，稍后重试: {0}", error.getClass().getSimpleName());
        }
        save(identity, member);
    }

    // ---------- 入群申请 ----------

    /** APPROVE 放行；REJECT 拒绝并给出原因；IGNORED 不处理、留给群管理员：原因为空是该群未在本插件启用，有原因是该群只通过不拒绝。 */
    public enum JoinOutcome { APPROVE, REJECT, IGNORED }
    public record JoinDecision(JoinOutcome outcome, String reason) {
        /** 只通过、不拒绝：没认出来的申请原样留给群管理员；原因保留下来只用于日志，不发给申请人。 */
        public JoinDecision forGroup(boolean approveOnly) {
            return approveOnly && outcome == JoinOutcome.REJECT ? new JoinDecision(JoinOutcome.IGNORED, reason) : this;
        }
    }

    static final String JOIN_NO_CODE = "请先在官网通过审核，再把官网的6位验证码填进入群申请";
    static final String JOIN_ONE_CODE = "入群申请里只填官网的6位验证码，不要写其他数字";
    static final String JOIN_WRONG_CODE = "验证码不对或已失效，请到官网查看你的6位验证码";
    static final String JOIN_BLOCKED = "验证码错误次数过多，请明天再申请或联系管理员";
    static final String JOIN_PAUSED = "验证码核对暂停，请稍后再申请或联系管理员";
    static final String JOIN_TAKEN = "这个QQ已关联其他官网账号，请联系管理员";
    static final String JOIN_OTHER_QQ = "该官网账号已关联本群另一个QQ，请联系管理员";

    /**
     * 核对一次入群申请。已关联且审核通过的成员不用验证码直接放行；其余人须填对官网验证码，且该官网账号审核通过。
     * 放行的同时写入关联，但标为「待入群」，收到入群事件或首次发言后才算在群内。官网账号查不到时抛异常，由调用方重试。
     */
    public JoinDecision admit(PluginMessagingIdentity identity, String nickname, List<String> answers, long appliedAt) {
        return admit(identity, nickname, answers, appliedAt, "");
    }

    /** @param union 申请事件里的 union_openid；能对上官网 QQ 登录的 unionid 时不看验证码，直接按该账号核对 */
    public synchronized JoinDecision admit(PluginMessagingIdentity identity, String nickname, List<String> answers, long appliedAt, String union) {
        if (!WebsiteGameBinding.usable(identity) || !groups.enabled(identity.groupOpenid())) return new JoinDecision(JoinOutcome.IGNORED, "");
        purge();
        var current = owner(identity);
        if (current.isPresent()) {
            var reason = refusal.apply(current.get());
            if (reason.isPresent()) return reject(reason.get());
            pendingJoin(current.get(), identity, nickname, appliedAt);
            return new JoinDecision(JoinOutcome.APPROVE, "");
        }
        var known = unionOwner(union);
        if (known.isPresent()) return approve(known.get(), identity, nickname, appliedAt, "union");
        String blocked = blocked(identity);
        if (blocked != null) return reject(blocked);
        var candidates = candidates(answers == null ? "" : String.join("\n", answers));
        if (candidates.isEmpty()) return reject(JOIN_NO_CODE);
        // 年份之类从不发放的数字不算；剩下的仍不止一个就不逐个试，免得一次申请猜多个码
        var likely = candidates.stream().filter(value -> !guessable(value)).toList();
        if (likely.size() > 1) return reject(JOIN_ONE_CODE);
        Long owner = match(identity, likely.isEmpty() ? candidates.getFirst() : likely.getFirst());
        return owner == null ? reject(JOIN_WRONG_CODE) : approve(owner, identity, nickname, appliedAt, "code");
    }

    private JoinDecision approve(Long owner, PluginMessagingIdentity identity, String nickname, long appliedAt, String by) {
        var reason = refusal.apply(owner);
        if (reason.isPresent()) return reject(reason.get());
        if (sameGroup(owner, identity)) return reject(JOIN_OTHER_QQ);
        try {
            link(owner, identity, nickname, by, Map.of("pendingJoin", true, "pendingAt", appliedAt, "verifiedAt", 0L));
        } catch (IllegalArgumentException | IllegalStateException error) {
            if (owner(identity).filter(value -> !value.equals(owner)).isPresent()) return reject(JOIN_TAKEN);
            throw error;
        }
        accepted(owner, identity);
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

    /** 文字里出现的独立 6 位数字（最多 5 个）；全角数字按半角处理。 */
    static List<String> candidates(String content) {
        if (content == null || content.length() < 6) return List.of();
        String text = NOISE.matcher(Normalizer.normalize(content, Normalizer.Form.NFKC)).replaceAll(" ");
        var found = new LinkedHashSet<String>();
        var matcher = CODE.matcher(text);
        while (matcher.find() && found.size() < 5) found.add(matcher.group());
        return List.copyOf(found);
    }

    /** 平时容易撞上或顺手就能试的数字不发：同一个数字、连号、重复的组合、年月。 */
    static boolean guessable(String code) {
        if (!code.matches("[0-9]{6}") || code.chars().distinct().count() == 1) return true;
        if ("01234567890".contains(code) || "09876543210".contains(code)) return true;
        return code.matches("(\\d)\\1(\\d)\\2(\\d)\\3|(\\d\\d)\\4\\4|(\\d{3})\\5|(19|20)[0-9]{2}(0[1-9]|1[0-2])");
    }

    private static String groupKey(PluginMessagingIdentity identity) {
        return "group:" + identity.groupOpenid();
    }

    /** 错误次数过多时的拒绝原因，否则为 null。 */
    private String blocked(PluginMessagingIdentity identity) {
        return count(key(identity)) >= MAX_MISSES ? JOIN_BLOCKED : count(groupKey(identity)) >= GROUP_MAX_MISSES ? JOIN_PAUSED : null;
    }

    private int count(String key) {
        var row = misses.get(key);
        return row == null ? 0 : row.size();
    }

    /** 后台查看：有效验证码数量、各群最近 24 小时的错误次数。 */
    public synchronized Map<String, Object> guard() {
        purge();
        List<Map<String, Object>> rows = new ArrayList<>();
        misses.forEach((key, row) -> {
            if (key.startsWith("group:")) rows.add(Map.of("group", groups.name(key.substring(6)), "misses", row.size(),
                    "paused", row.size() >= GROUP_MAX_MISSES));
        });
        return Map.of("activeCodes", codes.size(), "memberLimit", MAX_MISSES, "groupLimit", GROUP_MAX_MISSES, "groups", rows);
    }

    /** 管理员清除错误次数，恢复核对。 */
    public synchronized Map<String, Object> resetGuard() {
        misses.clear();
        return guard();
    }

    private void purge() {
        long now = clock.millis();
        for (Long owner : codes.entrySet().stream().filter(row -> row.getValue().seenAt() + CODE_IDLE <= now).map(Map.Entry::getKey).toList()) drop(owner);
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
        return owner > 0 && number(member.get("linkedAt")) > 0
                && (Boolean.TRUE.equals(member.get("hostPending")) || onConnection(accounts.identities(owner), identity))
                ? Optional.of(owner) : Optional.empty();
    }

    /** 还没有写进宿主的新关联；本插件内查询身份归属时一并算上（见 {@link LinkedUsers}）。 */
    Optional<Long> pendingOwner(PluginMessagingIdentity identity) {
        if (identity == null || !"official".equals(identity.protocol())) return Optional.empty();
        var member = member(identity);
        return Boolean.TRUE.equals(member.get("hostPending")) ? Optional.of(number(member.get("owner"))) : Optional.empty();
    }

    List<PluginMessagingIdentity> pendingIdentities(Long owner) {
        return documents.findByField(MEMBERS, "owner", owner.toString(), 1, 100).stream()
                .filter(row -> Boolean.TRUE.equals(row.get("hostPending"))).map(QqLinkService::identity).toList();
    }

    private static PluginMessagingIdentity identity(Map<String, Object> row) {
        return new PluginMessagingIdentity(string(row.get("protocol")), string(row.get("identityType")), string(row.get("identity")),
                string(row.get("appId")), string(row.get("groupOpenid")), string(row.get("connectionId")));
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
        if (accounts.owner(identity).isPresent() || pendingOwner(identity).isPresent()) return;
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
        // 刚通过申请核对并确认入群，等同于发过验证码
        if (Boolean.TRUE.equals(member.get("pendingJoin"))) next.put("verifiedAt", at);
        save(identity, next);
        return true;
    }

    private static boolean absent(Map<String, Object> member) {
        return Boolean.TRUE.equals(member.get("left")) || Boolean.TRUE.equals(member.get("pendingJoin"));
    }

    /** IN 在群内；PENDING 申请已通过、尚未确认入群；OUT 关联过但不在已启用的群；NEVER 从未关联。 */
    public enum Presence { IN, PENDING, OUT, NEVER }

    public Presence presence(Long owner) {
        var all = linkedIdentities(owner, true);
        if (all.isEmpty()) return legacy.state(owner) == LegacyMembers.State.IN ? Presence.IN : Presence.NEVER;
        boolean pending = false;
        for (var identity : all) {
            if (!groups.enabled(identity.groupOpenid())) continue;
            var member = member(identity);
            if (!absent(member)) return Presence.IN;
            pending |= Boolean.TRUE.equals(member.get("pendingJoin"));
        }
        return pending ? Presence.PENDING : Presence.OUT;
    }

    /** 该账号是否有在群内的已关联群身份。官方群身份只来自真实群事件；QQ 号身份须经验证码确认；老玩家认旧机器人的绑定。 */
    public boolean linked(Long owner) {
        return !present(owner).isEmpty() || legacyState(owner) == LegacyMembers.State.IN;
    }

    /** 老玩家的旧机器人绑定；关联过官方群身份的账号一律返回 NONE，以官方记录为准。 */
    public LegacyMembers.State legacyState(Long owner) {
        return linkedIdentities(owner, true).isEmpty() ? legacy.state(owner) : LegacyMembers.State.NONE;
    }

    /** 处理同步脚本标记的「刚解绑」老玩家；期间已用验证码关联或重新绑定的不踢。 */
    void drainLegacy(java.util.function.Consumer<Long> kick) {
        legacy.drain(owner -> { if (legacyState(owner) == LegacyMembers.State.GONE) kick.accept(owner); });
    }

    /** 除 except 外，该账号是否还在另一个已启用的群。 */
    public boolean presentElsewhere(Long owner, PluginMessagingIdentity except) {
        String key = key(except);
        return present(owner).stream().anyMatch(identity -> !key(identity).equals(key));
    }

    /** 确认此刻在群内：10 分钟内发过验证码，或退群之后又收到了入群事件 / 群内发言（已关联的玩家回群不用再发码）。 */
    public boolean provenInGroup(Long owner) {
        return verifiedAt(owner) > 0 || present(owner).stream().map(this::member)
                .anyMatch(member -> number(member.get("leftAt")) > 0 && number(member.get("joinedAt")) >= number(member.get("leftAt")));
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
            var identity = identity(row);
            if ((Boolean.TRUE.equals(row.get("hostPending")) || onConnection(identities, identity)) && seen.add(key(identity))) result.add(identity);
        }
        return result;
    }

    private void verified(Long owner, PluginMessagingIdentity identity, String nickname, long at) {
        var member = new LinkedHashMap<>(member(identity));
        member.put("owner", owner.toString());
        if (!clean(nickname).isBlank()) member.put("nickname", clean(nickname));
        member.putIfAbsent("nickname", "");
        member.put("left", false);
        member.put("pendingJoin", false);
        member.put("verifiedAt", at);
        if (number(member.get("linkedAt")) == 0) member.put("linkedAt", clock.millis());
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

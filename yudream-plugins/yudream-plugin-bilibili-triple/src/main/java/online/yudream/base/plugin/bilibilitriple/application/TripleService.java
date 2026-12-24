package online.yudream.base.plugin.bilibilitriple.application;

import java.time.Clock;
import java.util.*;
import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.bilibilitriple.infrastructure.BindingRepository;
import online.yudream.base.plugin.bilibilitriple.infrastructure.LoginStore;
import online.yudream.base.plugin.bilibilitriple.infrastructure.SessionVault;
import online.yudream.base.plugin.bilibilitriple.infrastructure.UidRegistry;
import online.yudream.base.plugin.bilibilitriple.infrastructure.SessionVault.Pending;
import online.yudream.base.plugin.bilibilitriple.risk.BiliFailure;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** 扫码 -> 临时会话，或经玩家同意加密保存 -> 只读核验。正式绑定只记归属，不存凭证。 */
public final class TripleService implements BilibiliTripleApi {
    private final PluginDocumentStore docs;
    private final SettingsService settings;
    private final BiliGateway gateway;
    private final BindingRepository bindings;
    private final SessionVault vault;
    private final Clock clock;
    private final UidRegistry uids;
    private final MediaCache media;
    private final LoginStore logins;
    private final AutoChecker auto;
    public TripleService(PluginDocumentStore docs, SettingsService settings, BiliGateway gateway,
                         BindingRepository bindings, SessionVault vault, Clock clock, UidRegistry uids, MediaCache media, LoginStore logins) {
        this.logins = logins; this.auto = new AutoChecker(settings, gateway, logins, uids, clock, this::complete, this::purge);
        this.uids = uids; this.media = media;
        this.docs = docs; this.settings = settings; this.gateway = gateway; this.bindings = bindings; this.vault = vault; this.clock = clock;
    }
    /** 把升级前已有的绑定、凭据与评论记录补进 UID 登记；可重复执行，管理员释放过的不会被旧记录带回来。 */
    public Map<String,Object> backfill() {
        int before = uids.all().size();
        for (var binding : bindings.all()) uids.restore(binding.mid(), binding.userId(), binding.name(), "bind", binding.boundAt());
        for (String collection : List.of("proofs", "comment_receipts")) for (int page = 1; ; page++) {
            var rows = docs.findAll(collection, page, 500);
            for (var row : rows) uids.restore(String.valueOf(row.get("mid")), String.valueOf(row.get("userId")), "",
                    collection.equals("proofs") && !"comment".equals(row.get("method")) ? "scan" : "comment", number(row, "verifiedAt"));
            if (rows.size() < 500) break;
        }
        return Map.of("added", uids.all().size() - before, "total", uids.all().size(), "conflicts", uids.all().stream().filter(UidRegistry.Entry::conflict).count());
    }
    @Override public void importVerified(String userId, String mid, long verifiedAt) { uids.restore(mid, userId, "", "review", verifiedAt); }
    @Override public Optional<Profile> profile(String mid) {
        return uids.find(mid).map(entry -> new Profile(mid, entry.name(), media.avatar(entry.face()), entry.conflict()));
    }
    public List<Map<String,Object>> videos() { return media.videos(settings.bvids()); }
    public List<Map<String,Object>> adminVideos() { return media.adminVideos(settings.bvids()); }
    public List<Map<String,Object>> saveVideo(String bvid, String title, String owner, String cover) {
        if (!settings.bvids().contains(bvid)) throw new IllegalArgumentException("请先在指定视频里添加并保存这个 BVID");
        media.saveVideo(bvid, title, owner, cover);
        return adminVideos();
    }

    @Override public boolean enabled() { return settings.enabled() && !settings.bvids().isEmpty(); }
    public Map<String,Object> meta() {
        Map<String,Object> out = new LinkedHashMap<>(settings.effective());
        out.put("configured", !settings.bvids().isEmpty());
        return out;
    }
    private void requireComments() {
        requireEnabled();
        if (!Boolean.TRUE.equals(settings.effective().get("commentEnabled"))) throw new IllegalStateException("评论口令审核未开放");
    }

    public synchronized Map<String,Object> startComment(String userId) {
        requireComments();
        var previous = docs.findById("comments", userId).orElse(Map.of());
        if (number(previous, "expiresAt") > clock.millis() && settings.policyKey().equals(previous.get("policy"))) return previous;
        String phrase = "已三连 " + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Map<String,Object> challenge = Map.of("phrase", phrase, "bvid", settings.bvids().getFirst(),
                "policy", settings.policyKey(), "createdAt", clock.millis(), "expiresAt", clock.millis() + 86_400_000L);
        docs.save("comments", userId, challenge);
        return challenge;
    }

    public synchronized Map<String,Object> checkComment(String userId) {
        requireComments();
        var challenge = docs.findById("comments", userId).orElseThrow(() -> new IllegalArgumentException("请先领取评论口令"));
        if (number(challenge, "expiresAt") <= clock.millis() || !settings.policyKey().equals(challenge.get("policy")))
            throw new IllegalArgumentException("口令已失效，请重新领取");
        rate(userId);
        String bvid = (String) challenge.get("bvid");
        String phrase = ((String) challenge.get("phrase")).replace(" ", "");
        long from = number(challenge, "createdAt") / 1000;
        // 口令是公开评论，别人可能照抄；最早发出的那条才是本人的
        for (var reply : gateway.recentComments(bvid, from).stream().sorted(Comparator.comparingLong(BiliGateway.Comment::createdSeconds)).toList()) {
            if (reply.createdSeconds() < from || !reply.text().replaceAll("\\s+", "").equals(phrase)
                    || !reply.id().matches("[1-9][0-9]*") || !reply.mid().matches("[1-9][0-9]*")) continue;
            requireSameAccount(userId, reply.mid(), reply.name(), reply.face());
            if (bindings.find(userId).filter(binding -> !binding.mid().equals(reply.mid())).isPresent())
                throw new IllegalStateException("请使用已绑定的 B 站账号评论");
            requireComments();
            if (!settings.policyKey().equals(challenge.get("policy")) || number(challenge, "expiresAt") <= clock.millis()) break;
            var used = docs.findById("comment_receipts", reply.id());
            if (used.isPresent() && !userId.equals(used.get().get("userId"))) continue;
            uids.claim(reply.mid(), userId, reply.name(), reply.face(), "comment", clock.millis());
            docs.save("comment_receipts", reply.id(), Map.of("userId", userId, "mid", reply.mid(), "bvid", bvid));
            docs.save("proofs", userId, Map.of("userId", userId, "method", "comment", "mid", reply.mid(),
                    "bvid", bvid, "policy", challenge.get("policy"), "verifiedAt", clock.millis(),
                    "expiresAt", clock.millis() + settings.number("proofMinutes") * 60_000L));
            docs.delete("comments", userId);
            return Map.of("completed", true, "message", "评论口令核验成功", "account", profileOf(reply.mid(), reply.name()));
        }
        return Map.of("completed", false, "message", "暂未找到匹配的评论，请确认已在指定视频下单独发布完整口令，稍后再试");
    }

    public AutoChecker auto() { return auto; }
    /** @param remember 玩家已看到说明并同意加密保存登录；旧页面不传，仍是临时授权 */
    public synchronized Map<String,Object> startQr(String userId, boolean consent, boolean remember) {
        requireEnabled();
        if (!consent) throw new IllegalArgumentException("请先同意临时读取 B站账号与三连状态");
        LoginStore.Key key = logins.key();
        if (key == LoginStore.Key.MISSING) throw new BiliFailure("credential_key", 503, "官网还没有配置好加密保存，暂时不能扫码，请联系管理员", 0);
        boolean keep = remember && key == LoginStore.Key.READY;
        rate(userId);
        BiliGateway.Qr qr = gateway.generateQr();
        String ticket = UUID.randomUUID().toString();
        vault.save(userId, new Pending(ticket, qr.key(), qr.url(), qr.cookie(), qr.expiresAt(), clock.millis() + settings.number("pollIntervalSeconds") * 1000L, null, 0, keep));
        docs.save(TEMPORARY, userId, Map.of("userId", userId, "until", qr.expiresAt()));
        docs.delete("proofs", userId);
        return Map.of("ticket", ticket, "url", qr.url(), "expiresAt", qr.expiresAt(), "pollIntervalSeconds", settings.number("pollIntervalSeconds"),
                "remember", keep, "notice", remember && !keep ? "官网暂时不能保存登录，这次只能核验一次，请告诉管理员" : "");
    }
    public synchronized Map<String,Object> pollQr(String userId, String ticket) {
        requireEnabled();
        // 已经保存成功、但上一次的回应没送到
        var kept = logins.find(userId).filter(LoginStore.Login::usable).filter(login -> !login.ticket().isEmpty() && login.ticket().equals(ticket));
        if (kept.isPresent()) return Map.of("status", "success", "message", "扫码已确认", "saved", true, "account", account(kept.get().mid(), kept.get().name(), false));
        Pending pending = vault.find(userId).orElseThrow(() -> new IllegalArgumentException("二维码不存在，请重新生成"));
        if (ticket == null || !pending.ticket().equals(ticket)) throw new IllegalArgumentException("二维码不属于当前会话");
        if (pending.candidate() != null) {
            if (clock.millis() >= pending.candidateUntil()) { vault.delete(userId); return Map.of("status", "expired", "message", "临时会话已过期，请重新扫码"); }
            return Map.of("status", "success", "message", "扫码已确认", "account", account(pending.candidate(), false));
        }
        if (clock.millis() >= pending.expiresAt()) { vault.delete(userId); return Map.of("status", "expired", "message", "二维码已过期，请重新生成"); }
        if (clock.millis() < pending.nextPollAt()) throw new BiliFailure("poll_rate", 429, "请等待后再查询扫码状态", (pending.nextPollAt() - clock.millis() + 999) / 1000);
        vault.save(userId, new Pending(pending.ticket(), pending.qrKey(), pending.url(), pending.cookie(), pending.expiresAt(), clock.millis() + settings.number("pollIntervalSeconds") * 1000L, null, 0, pending.remember()));
        BiliGateway.Login login = gateway.pollQr(pending.qrKey(), pending.cookie());
        if (login.session() != null && login.status().equals("success")) {
            BiliGateway.Session candidate = login.session();
            // 扫码确认就已证明 UID 归本人，三连没做完也记下，免得同一个 B 站号再去注册别的账号
            try {
                requireSameAccount(userId, candidate.mid(), candidate.name(), login.face());
                uids.claim(candidate.mid(), userId, candidate.name(), login.face(), "scan", clock.millis());
            }
            catch (IllegalStateException taken) { vault.delete(userId); throw taken; }
            var existing = bindings.find(userId);
            if (existing.isPresent() && !existing.get().mid().equals(candidate.mid())) { vault.delete(userId); throw new IllegalArgumentException("已正式绑定其他 B站账号，不能自行换绑"); }
            // 名下有几个早已登记的号时可以换着用：旧号的登录立即删除
            logins.find(userId).filter(old -> !old.mid().equals(candidate.mid())).ifPresent(old -> logins.forget(userId));
            if (pending.remember()) try {
                logins.save(userId, candidate, ticket);
                vault.delete(userId);
                return Map.of("status", "success", "message", "扫码已确认，登录信息已加密保存", "saved", true, "account", account(candidate, false));
            } catch (BiliFailure unavailable) { /* 保存不了就退回临时授权，不能存成明文 */ }
            long until = clock.millis() + settings.number("sessionMinutes") * 60_000L;
            docs.save(TEMPORARY, userId, Map.of("userId", userId, "until", until));
            vault.save(userId, new Pending(ticket, "", "", "", pending.expiresAt(), 0, candidate, until, false));
            return Map.of("status", "success", "message", "扫码已确认，尚未正式绑定", "account", account(candidate, false));
        }
        if (login.status().equals("expired")) vault.delete(userId);
        return Map.of("status", login.status(), "message", login.message());
    }
    /**
     * 一个官网账号只认已经登记的 B 站号，解绑也不能换，免得换号开小号。
     * 新扫的号照样记到他名下，以后不能拿去注册别的官网账号；确实要换由管理员释放旧号。
     */
    private void requireSameAccount(String userId, String mid, String name, String face) {
        bindings.requireOwnershipAvailable(userId, mid);
        if (!uids.lockedOut(userId, mid)) return;
        uids.claim(mid, userId, name, face, UidRegistry.SWITCH, clock.millis());
        var mine = uids.usable(userId).getFirst();
        throw new IllegalStateException("你的官网账号已登记 B 站号" + (mine.name().isBlank() ? "" : "「" + mine.name() + "」") + "（UID " + mine.mid()
                + "），不能换成别的号。刚才的号也记在你名下了，不能用来注册其他账号。确实要换请联系管理员。");
    }
    public Map<String,Object> status(String userId) {
        Map<String,Object> out = new LinkedHashMap<>();
        var permanent = bindings.find(userId);
        out.put("bound", permanent.isPresent());
        permanent.ifPresent(b -> { out.put("mid", b.mid()); out.put("name", b.name()); out.put("boundAt", b.boundAt()); });
        out.put("accounts", uids.usable(userId).stream().map(entry -> profileOf(entry.mid(), entry.name())).toList());
        var login = logins.find(userId);
        temporary(userId).ifPresentOrElse(session -> out.put("candidate", account(session, false)),
                () -> login.filter(LoginStore.Login::usable).ifPresent(saved -> out.put("candidate", account(saved.mid(), saved.name(), false))));
        login.ifPresent(saved -> out.put("login", Map.of("mid", saved.mid(), "name", saved.name(), "saved", saved.usable(), "savedAt", saved.savedAt(), "expiresAt", saved.expiresAt(),
                "checkedAt", saved.checkedAt(), "message", saved.usable() ? logins.key() == LoginStore.Key.READY ? "" : "官网暂时不能自动检测三连，请联系管理员" : problem(saved.problem()))));
        out.put("autoCheck", settings.autoCheck() && logins.key() == LoginStore.Key.READY);
        boolean verified = evidence(userId).isPresent();
        out.put("verified", verified);
        if (verified) {
            var proof = docs.findById("proofs", userId).orElse(Map.of());
            out.put("method", proof.getOrDefault("method", "triple"));
            out.put("bvid", proof.getOrDefault("bvid", ""));
            out.put("account", profileOf(String.valueOf(proof.get("mid")), ""));
        }
        return out;
    }
    public synchronized Map<String,Object> confirm(String userId) {
        requireEnabled();
        BiliGateway.Session session = temporary(userId).or(() -> saved(userId)).orElseThrow(() -> new IllegalArgumentException("请先扫码确认 B站账号"));
        requireSameAccount(userId, session.mid(), session.name(), "");
        uids.claim(session.mid(), userId, session.name(), "", "bind", clock.millis());
        var binding = bindings.confirm(userId, session, clock.millis());
        return Map.of("bound", true, "mid", binding.mid(), "name", binding.name(), "boundAt", binding.boundAt());
    }
    public synchronized Map<String,Object> check(String userId) {
        requireEnabled(); rate(userId);
        var login = temporary(userId).isPresent() ? Optional.<LoginStore.Login>empty() : logins.find(userId).filter(LoginStore.Login::usable);
        BiliGateway.Session session = temporary(userId).or(() -> saved(userId))
                .orElseThrow(() -> new IllegalArgumentException(logins.find(userId).map(old -> problem(old.problem())).orElse("请先扫码登录 B站")));
        requireSameAccount(userId, session.mid(), session.name(), "");
        // 早期记录可能只有 UID：趁本人会话还在，把昵称和头像补齐
        boolean incomplete = uids.find(session.mid()).map(entry -> entry.name().isBlank() || entry.face().isBlank()).orElse(true);
        var known = incomplete ? gateway.face(session) : new BiliGateway.Face("", "");
        uids.claim(session.mid(), userId, known.name().isBlank() ? session.name() : known.name(), known.face(), "scan", clock.millis());
        docs.delete("proofs", userId);
        List<BiliGateway.Video> results;
        try { results = gateway.checkTriples(session, settings.bvids(), settings.coinsRequired()); }
        catch (BiliFailure e) { if (e.kind().equals("expired")) { vault.delete(userId); login.ifPresent(old -> logins.invalidate(old, LoginStore.EXPIRED)); } throw e; }
        login.ifPresent(used -> logins.touch(used, clock.millis(), settings.policyKey()));
        Optional<BiliGateway.Video> passed = results.stream().filter(BiliGateway.Video::completed).findFirst();
        passed.ifPresent(video -> docs.save("proofs", userId, Map.of("userId", userId, "mid", session.mid(), "bvid", video.bvid(), "policy", settings.policyKey(), "verifiedAt", clock.millis(), "expiresAt", clock.millis() + settings.number("proofMinutes") * 60_000L)));
        results.stream().filter(BiliGateway.Video::completed).forEach(video -> complete(userId, session.mid(), video.bvid()));
        List<Map<String,Object>> videos = results.stream().map(v -> Map.<String,Object>of("bvid", v.bvid(), "liked", v.liked(), "coins", v.coins(), "favoured", v.favoured(), "completed", v.completed())).toList();
        int unknown = settings.bvids().size() - results.size();
        return Map.of("mid", session.mid(), "name", session.name(), "completed", passed.isPresent(), "videos", videos, "message", passed.isPresent() ? "已完成指定视频三连，可返回注册审核。奖励进服后自动发放，每个视频只能领一次"
                : unknown > 0 ? "有 " + unknown + " 个视频暂时查不到，其余还没有完成三连。请完成点赞、投币和收藏，稍后再检测" : "请完成点赞、投币和收藏后重新检测");
    }
    @Override public Optional<Evidence> evidence(String userId) {
        if (!enabled()) return Optional.empty();
        return docs.findById("proofs", userId).filter(p -> settings.policyKey().equals(p.get("policy")))
                .filter(p -> !"comment".equals(p.get("method")) || Boolean.TRUE.equals(settings.effective().get("commentEnabled")))
                .filter(p -> number(p, "expiresAt") > clock.millis())
                .filter(p -> bindings.find(userId).map(b -> b.mid().equals(p.get("mid"))).orElse(true))
                .filter(p -> bindings.all().stream().noneMatch(binding -> binding.mid().equals(p.get("mid")) && !binding.userId().equals(userId)))
                // 凭据与 UID 登记缺一不可：登记先写，凭据后写，登记被释放后凭据同时失效
                .filter(p -> uids.owns(userId, String.valueOf(p.get("mid"))))
                .map(p -> new Evidence(userId, String.valueOf(p.get("mid")), String.valueOf(p.get("bvid")), number(p, "verifiedAt"), number(p, "expiresAt")));
    }
    /** 解绑：临时授权和保存的登录全部删除；UID 归属记录保留，用来防止重复领取。 */
    public void reset(String userId) {
        // 别人的核验可能正占着锁查 B 站：先删凭证，再排队收尾
        logins.forget(userId); vault.delete(userId);
        finishReset(userId);
    }
    private synchronized void finishReset(String userId) { vault.delete(userId); logins.forget(userId); docs.delete("comments", userId); docs.delete("proofs", userId); }
    public synchronized void adminUnbind(String userId, String reviewer, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 500) throw new IllegalArgumentException("请填写解绑原因（最多 500 字）");
        if (bindings.find(userId).isEmpty()) throw new IllegalArgumentException("绑定不存在");
        String audit = UUID.randomUUID().toString();
        docs.save("audit", audit, Map.of("actor", reviewer, "userId", userId, "action", "unbind_requested", "reason", reason, "at", clock.millis()));
        bindings.unbind(userId); reset(userId);
        docs.save("audit", audit, Map.of("actor", reviewer, "userId", userId, "action", "unbound", "reason", reason, "at", clock.millis()));
    }
    public Map<String,Object> adminBindings(int page, int size, String keyword) {
        List<BindingRepository.Binding> found = bindings.all().stream().filter(b -> keyword.isBlank() || b.userId().contains(keyword) || b.mid().contains(keyword) || b.name().contains(keyword)).sorted(Comparator.comparingLong(BindingRepository.Binding::boundAt).reversed()).toList();
        int from = Math.min((page - 1) * size, found.size());
        return Map.of("records", found.subList(from, Math.min(from + size, found.size())).stream().map(b -> Map.<String,Object>of("userId", b.userId(), "mid", b.mid(), "name", b.name(), "boundAt", b.boundAt())).toList(), "total", found.size());
    }
    /** 全部 UID 登记；按 UID、昵称或官网账号 ID 查找，有冲突的排在最前。 */
    public Map<String,Object> adminUids(int page, int size, String keyword, boolean conflictsOnly) {
        String needle = keyword.trim();
        var found = uids.all().stream().filter(e -> !conflictsOnly || e.conflict())
                .filter(e -> needle.isEmpty() || e.mid().contains(needle) || e.name().contains(needle) || e.owners().stream().anyMatch(owner -> owner.contains(needle))).toList();
        int from = Math.min((page - 1) * size, found.size());
        return Map.of("total", found.size(), "conflicts", uids.all().stream().filter(UidRegistry.Entry::conflict).count(),
                "records", found.subList(from, Math.min(from + size, found.size())).stream().map(e -> Map.<String,Object>of("mid", e.mid(), "name", e.name(),
                        "avatar", media.avatar(e.face()), "owners", e.owners(), "conflict", e.conflict(), "method", e.method(), "firstAt", e.firstAt(), "lastAt", e.lastAt())).toList());
    }
    /** 把一个 UID 从某个官网账号名下释放，之后可用于其他账号。正式绑定要先解绑；解绑本身不释放 UID。 */
    public synchronized void adminRelease(String mid, String userId, String reviewer, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 500) throw new IllegalArgumentException("请填写释放原因（最多 500 字）");
        if (!uids.owns(userId, mid)) throw new IllegalArgumentException("这个 UID 没有登记在该账号下");
        if (bindings.find(userId).filter(binding -> binding.mid().equals(mid)).isPresent()) throw new IllegalStateException("该账号还正式绑定着这个 B 站账号，请先解绑再释放");
        String audit = UUID.randomUUID().toString();
        docs.save("audit", audit, Map.of("actor", reviewer, "userId", userId, "mid", mid, "action", "uid_release_requested", "reason", reason, "at", clock.millis()));
        uids.release(mid, userId, clock.millis());
        if (docs.findById("proofs", userId).filter(proof -> mid.equals(proof.get("mid"))).isPresent()) docs.delete("proofs", userId);
        if (temporary(userId).filter(session -> session.mid().equals(mid)).isPresent()) vault.delete(userId);
        if (logins.find(userId).filter(login -> login.mid().equals(mid)).isPresent()) logins.forget(userId);
        docs.save("audit", audit, Map.of("actor", reviewer, "userId", userId, "mid", mid, "action", "uid_released", "reason", reason, "at", clock.millis()));
    }
    /** 安全事件或换密钥时用：删除全部已保存的登录，玩家下次进服会被提醒重新扫码。 */
    public synchronized int adminClearLogins(String reviewer, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 500) throw new IllegalArgumentException("请填写清空原因（最多 500 字）");
        int count = logins.clear();
        docs.save("audit", UUID.randomUUID().toString(), Map.of("actor", reviewer, "action", "logins_cleared", "count", count, "reason", reason, "at", clock.millis()));
        return count;
    }
    public Map<String,Object> autoState() { return Map.of("key", logins.key().name(), "message", logins.keyProblem(), "waiting", auto.waiting()); }
    /** 密钥有问题时，直接写在后台设置页「进服自动检测」的说明里。 */
    @SuppressWarnings("unchecked") public Map<String,Object> withKeyNotice(Map<String,Object> schema) {
        String notice = logins.keyProblem();
        if (!notice.isEmpty()) for (var section : (List<Map<String,Object>>) schema.get("sections")) for (var field : (List<Map<String,Object>>) section.get("fields"))
            if ("autoCheckEnabled".equals(field.get("key"))) field.put("help", "⚠ " + notice);
        return schema;
    }
    private static String problem(String code) {
        return switch (code) {
            case LoginStore.EXPIRED -> "B 站登录已失效，三连不能自动检测了，请重新扫一次码";
            case LoginStore.DAMAGED -> "保存的 B 站登录读不出来，已经删除，请重新扫一次码";
            case LoginStore.CLEARED -> "管理员清空了保存的 B 站登录，请重新扫一次码";
            default -> "请先扫码登录 B站";
        };
    }
    // ---- 完成记录：奖励只认这里，不认几分钟就过期的核验凭据 ----
    private static final String COMPLETIONS = "completions";
    private final Map<String, Completion> recent = new java.util.concurrent.ConcurrentHashMap<>();
    private void complete(String userId, String mid, String bvid) {
        String id = userId + ":" + mid + ":" + bvid;
        var done = new Completion(userId, mid, bvid, clock.millis());
        if (docs.findById(COMPLETIONS, id).isEmpty())
            docs.save(COMPLETIONS, id, Map.of("userId", userId, "mid", mid, "bvid", bvid, "verifiedAt", done.verifiedAt()));
        recent.values().removeIf(old -> old.verifiedAt() < clock.millis() - 3_600_000L);
        recent.put(id, done);
    }
    @Override public List<Completion> completions(String userId) {
        return docs.findByField(COMPLETIONS, "userId", userId, 1, 200).stream()
                .map(row -> new Completion(userId, String.valueOf(row.get("mid")), String.valueOf(row.get("bvid")), number(row, "verifiedAt")))
                .filter(done -> uids.owns(userId, done.mid())).toList();
    }
    @Override public List<Completion> recentCompletions(long since) { return recent.values().stream().filter(done -> done.verifiedAt() >= since).toList(); }
    @Override public List<PromoVideo> promoVideos() {
        return videos().stream().map(video -> new PromoVideo(String.valueOf(video.get("bvid")), String.valueOf(video.getOrDefault("title", "")))).toList();
    }
    @Override public Optional<Profile> account(String userId) {
        return uids.usable(userId).stream().max(Comparator.comparingLong(UidRegistry.Entry::lastAt)).map(entry -> new Profile(entry.mid(), entry.name(), "", entry.conflict()));
    }
    @Override public boolean scanActive(String userId) {
        return temporary(userId).isPresent() || logins.find(userId).filter(LoginStore.Login::usable).isPresent();
    }
    @Override public Optional<SavedLogin> savedLogin(String userId) { return logins.find(userId).map(login -> new SavedLogin(login.mid(), login.name(), login.usable())); }
    @Override public String autoCheck(String userId, List<String> bvids) { return auto.request(userId, bvids); }
    @Override public Map<String,Long> recentlyExpired(long since) { return auto.recentlyExpired(since); }
    @Override public void forgetLogin(String userId) { reset(userId); }
    /** 扫码和检测共用一个冷却：告诉游戏端扫码开始后要等几秒才能检测。 */
    @Override public Map<String,Object> startScan(String userId) {
        var out = new LinkedHashMap<>(startQr(userId, true, true));
        out.put("checkAfterSeconds", settings.cooldownSeconds());
        return out;
    }
    /** 查询太快、网络不通这类临时问题不算扫码失败：二维码还有效，让页面和游戏端接着等。 */
    @Override public Map<String,Object> pollScan(String userId, String ticket) {
        try { return pollQr(userId, ticket); }
        catch (BiliFailure e) {
            if (!List.of("poll_rate", "busy", BiliFailure.UNREACHABLE).contains(e.kind())) throw e;
            return Map.of("status", "waiting", "message", e.getMessage());
        }
    }
    @Override public Map<String,Object> verify(String userId) { return check(userId); }

    private Map<String,Object> profileOf(String mid, String name) {
        var entry = uids.find(mid);
        return Map.of("mid", mid, "name", entry.map(UidRegistry.Entry::name).filter(value -> !value.isBlank()).orElse(name),
                "avatar", entry.map(value -> media.avatarSoon(value.face())).orElse(""));
    }
    private static final String TEMPORARY = "temporary";
    /** 每天一次：删掉过期的保存登录，以及过期后没人再来碰的二维码和临时授权。 */
    public void purge() {
        logins.purge();
        for (var row : docs.findAll(TEMPORARY, 1, 500)) if (number(row, "until") <= clock.millis()) {
            String userId = String.valueOf(row.get("userId"));
            temporary(userId); // 过期的会在这里删除，刚重新扫码的不动
            docs.delete(TEMPORARY, userId);
        }
    }
    private Optional<BiliGateway.Session> saved(String userId) { return logins.find(userId).flatMap(logins::session); }
    private Optional<BiliGateway.Session> temporary(String userId) {
        var pending = vault.find(userId);
        if (pending.isPresent() && pending.get().candidateUntil() > clock.millis()) return Optional.ofNullable(pending.get().candidate());
        if (pending.isPresent() && ((pending.get().candidate() == null && pending.get().expiresAt() <= clock.millis())
                || (pending.get().candidate() != null && pending.get().candidateUntil() <= clock.millis()))) vault.delete(userId);
        return Optional.empty();
    }
    private void rate(String userId) {
        synchronized (rateLocks[Math.floorMod(userId.hashCode(), rateLocks.length)]) {
            long now = clock.millis();
            for (int attempt = 0; attempt < 8; attempt++) {
                Map<String,Object> state = docs.findById("rate", userId).orElse(Map.of("revision", 0L, "hits", List.of()));
                List<Long> hits = new ArrayList<>();
                if (state.get("hits") instanceof List<?> saved) for (Object value : saved) if (value instanceof Number n && now - n.longValue() < 60_000) hits.add(n.longValue());
                if (!hits.isEmpty() && now - hits.getLast() < settings.cooldownSeconds() * 1000L) throw new BiliFailure("cooldown", 429, "操作较频繁，请等待冷却", Math.max(1, (hits.getLast() + settings.cooldownSeconds() * 1000L - now + 999) / 1000));
                if (hits.size() >= settings.windowMax()) throw new BiliFailure("quota", 429, "一分钟内操作次数已达上限", Math.max(1, (hits.getFirst() + 60_000 - now + 999) / 1000));
                hits.add(now);
                long revision = number(state, "revision");
                Map<String,Object> updated = Map.of("revision", revision + 1, "hits", hits);
                if (docs.updateIfFieldAtMost("rate", userId, "revision", revision, updated)) return;
                if (revision == 0 && !docs.findById("rate", userId).isPresent()) {
                    try { docs.save("rate", userId, Map.of("revision", 0L, "hits", List.of())); } catch (RuntimeException ignored) { }
                }
            }
            throw new BiliFailure("busy", 429, "请求较多，请稍后重试", 2);
        }
    }
    private final Object[] rateLocks = java.util.stream.IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();
    private void requireEnabled() { if (!enabled()) throw new IllegalStateException("三连尚未开放，请管理员先启用并配置视频"); }
    private Map<String,Object> account(BiliGateway.Session s, boolean bound) { return account(s.mid(), s.name(), bound); }
    private Map<String,Object> account(String mid, String name, boolean bound) { var out = new LinkedHashMap<>(profileOf(mid, name)); out.put("bound", bound); return out; }
    private static long number(Map<String,Object> map, String key) { return ((Number) map.getOrDefault(key, 0L)).longValue(); }
}

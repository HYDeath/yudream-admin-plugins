package online.yudream.base.plugin.bilibilitriple.application;

import java.time.Clock;
import java.util.*;
import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.bilibilitriple.infrastructure.BindingRepository;
import online.yudream.base.plugin.bilibilitriple.infrastructure.SessionVault;
import online.yudream.base.plugin.bilibilitriple.infrastructure.SessionVault.Pending;
import online.yudream.base.plugin.bilibilitriple.risk.BiliFailure;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** Scan -> temporary session -> read-only verification -> explicit permanent binding. */
public final class TripleService implements BilibiliTripleApi {
    private final PluginDocumentStore docs;
    private final SettingsService settings;
    private final BiliGateway gateway;
    private final BindingRepository bindings;
    private final SessionVault vault;
    private final Clock clock;
    public TripleService(PluginDocumentStore docs, SettingsService settings, BiliGateway gateway,
                         BindingRepository bindings, SessionVault vault, Clock clock) {
        this.docs = docs; this.settings = settings; this.gateway = gateway; this.bindings = bindings; this.vault = vault; this.clock = clock;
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
        for (var reply : gateway.recentComments(bvid, from)) {
            if (reply.createdSeconds() < from || !reply.text().replaceAll("\\s+", "").equals(phrase)
                    || !reply.id().matches("[1-9][0-9]*") || !reply.mid().matches("[1-9][0-9]*")) continue;
            bindings.requireOwnershipAvailable(userId, reply.mid());
            if (bindings.find(userId).filter(binding -> !binding.mid().equals(reply.mid())).isPresent())
                throw new IllegalStateException("请使用已绑定的 B 站账号评论");
            requireComments();
            if (!settings.policyKey().equals(challenge.get("policy")) || number(challenge, "expiresAt") <= clock.millis()) break;
            var used = docs.findById("comment_receipts", reply.id());
            if (used.isPresent() && !userId.equals(used.get().get("userId"))) continue;
            docs.save("comment_receipts", reply.id(), Map.of("userId", userId, "mid", reply.mid(), "bvid", bvid));
            docs.save("proofs", userId, Map.of("userId", userId, "method", "comment", "mid", reply.mid(),
                    "bvid", bvid, "policy", challenge.get("policy"), "verifiedAt", clock.millis(),
                    "expiresAt", clock.millis() + settings.number("proofMinutes") * 60_000L));
            docs.delete("comments", userId);
            return Map.of("completed", true, "message", "评论口令核验成功");
        }
        return Map.of("completed", false, "message", "暂未找到匹配的评论，请确认已在指定视频下单独发布完整口令，稍后再试");
    }

    public synchronized Map<String,Object> startQr(String userId, boolean consent) {
        requireEnabled();
        if (!consent) throw new IllegalArgumentException("请先同意临时读取 B站账号与三连状态");
        rate(userId);
        BiliGateway.Qr qr = gateway.generateQr();
        String ticket = UUID.randomUUID().toString();
        vault.save(userId, new Pending(ticket, qr.key(), qr.url(), qr.cookie(), qr.expiresAt(), clock.millis() + settings.number("pollIntervalSeconds") * 1000L, null, 0));
        docs.delete("proofs", userId);
        return Map.of("ticket", ticket, "url", qr.url(), "expiresAt", qr.expiresAt(), "pollIntervalSeconds", settings.number("pollIntervalSeconds"));
    }
    public synchronized Map<String,Object> pollQr(String userId, String ticket) {
        requireEnabled();
        Pending pending = vault.find(userId).orElseThrow(() -> new IllegalArgumentException("二维码不存在，请重新生成"));
        if (ticket == null || !pending.ticket().equals(ticket)) throw new IllegalArgumentException("二维码不属于当前会话");
        if (pending.candidate() != null) {
            if (clock.millis() >= pending.candidateUntil()) { vault.delete(userId); return Map.of("status", "expired", "message", "临时会话已过期，请重新扫码"); }
            return Map.of("status", "success", "message", "扫码已确认", "account", account(pending.candidate(), false));
        }
        if (clock.millis() >= pending.expiresAt()) { vault.delete(userId); return Map.of("status", "expired", "message", "二维码已过期，请重新生成"); }
        if (clock.millis() < pending.nextPollAt()) throw new BiliFailure("poll_rate", 429, "请等待后再查询扫码状态", (pending.nextPollAt() - clock.millis() + 999) / 1000);
        vault.save(userId, new Pending(pending.ticket(), pending.qrKey(), pending.url(), pending.cookie(), pending.expiresAt(), clock.millis() + settings.number("pollIntervalSeconds") * 1000L, null, 0));
        BiliGateway.Login login = gateway.pollQr(pending.qrKey(), pending.cookie());
        if (login.session() != null && login.status().equals("success")) {
            BiliGateway.Session candidate = login.session();
            var existing = bindings.find(userId);
            if (existing.isPresent() && !existing.get().mid().equals(candidate.mid())) { vault.delete(userId); throw new IllegalArgumentException("已正式绑定其他 B站账号，不能自行换绑"); }
            vault.save(userId, new Pending(ticket, "", "", "", pending.expiresAt(), 0, candidate, clock.millis() + settings.number("sessionMinutes") * 60_000L));
            return Map.of("status", "success", "message", "扫码已确认，尚未正式绑定", "account", account(candidate, false));
        }
        if (login.status().equals("expired")) vault.delete(userId);
        return Map.of("status", login.status(), "message", login.message());
    }
    public Map<String,Object> status(String userId) {
        Map<String,Object> out = new LinkedHashMap<>();
        var permanent = bindings.find(userId);
        out.put("bound", permanent.isPresent());
        permanent.ifPresent(b -> { out.put("mid", b.mid()); out.put("name", b.name()); out.put("boundAt", b.boundAt()); });
        candidate(userId).ifPresent(session -> out.put("candidate", account(session, false)));
        boolean verified = evidence(userId).isPresent();
        out.put("verified", verified);
        if (verified) {
            var proof = docs.findById("proofs", userId).orElse(Map.of());
            out.put("method", proof.getOrDefault("method", "triple"));
        }
        return out;
    }
    public synchronized Map<String,Object> confirm(String userId) {
        requireEnabled();
        BiliGateway.Session session = candidate(userId).orElseThrow(() -> new IllegalArgumentException("请先扫码确认 B站账号"));
        var binding = bindings.confirm(userId, session, clock.millis());
        // Keep no second copy of the Cookie after permanent binding.
        vault.delete(userId);
        return Map.of("bound", true, "mid", binding.mid(), "name", binding.name(), "boundAt", binding.boundAt());
    }
    public synchronized Map<String,Object> check(String userId) {
        requireEnabled(); rate(userId);
        BiliGateway.Session session = candidate(userId).orElseGet(() -> bindings.find(userId).map(bindings::session).orElseThrow(() -> new IllegalArgumentException("请先扫码登录 B站")));
        bindings.requireOwnershipAvailable(userId, session.mid());
        docs.delete("proofs", userId);
        List<BiliGateway.Video> results;
        try { results = gateway.checkTriples(session, settings.bvids(), settings.coinsRequired()); }
        catch (BiliFailure e) { if (e.kind().equals("expired")) vault.delete(userId); throw e; }
        Optional<BiliGateway.Video> passed = results.stream().filter(BiliGateway.Video::completed).findFirst();
        passed.ifPresent(video -> docs.save("proofs", userId, Map.of("userId", userId, "mid", session.mid(), "bvid", video.bvid(), "policy", settings.policyKey(), "verifiedAt", clock.millis(), "expiresAt", clock.millis() + settings.number("proofMinutes") * 60_000L)));
        List<Map<String,Object>> videos = results.stream().map(v -> Map.<String,Object>of("bvid", v.bvid(), "liked", v.liked(), "coins", v.coins(), "favoured", v.favoured(), "completed", v.completed())).toList();
        return Map.of("mid", session.mid(), "name", session.name(), "completed", passed.isPresent(), "videos", videos, "message", passed.isPresent() ? "已完成指定视频三连，可返回注册审核" : "请完成点赞、投币和收藏后重新检测");
    }
    @Override public Optional<Evidence> evidence(String userId) {
        if (!enabled()) return Optional.empty();
        return docs.findById("proofs", userId).filter(p -> settings.policyKey().equals(p.get("policy")))
                .filter(p -> !"comment".equals(p.get("method")) || Boolean.TRUE.equals(settings.effective().get("commentEnabled")))
                .filter(p -> number(p, "expiresAt") > clock.millis())
                .filter(p -> bindings.find(userId).map(b -> b.mid().equals(p.get("mid"))).orElse(true))
                .filter(p -> bindings.all().stream().noneMatch(binding -> binding.mid().equals(p.get("mid")) && !binding.userId().equals(userId)))
                .map(p -> new Evidence(userId, String.valueOf(p.get("mid")), String.valueOf(p.get("bvid")), number(p, "verifiedAt"), number(p, "expiresAt")));
    }
    public synchronized void reset(String userId) { vault.delete(userId); docs.delete("comments", userId); docs.delete("proofs", userId); }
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
    private Optional<BiliGateway.Session> candidate(String userId) {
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
    private static Map<String,Object> account(BiliGateway.Session s, boolean bound) { return Map.of("mid", s.mid(), "name", s.name(), "bound", bound); }
    private static long number(Map<String,Object> map, String key) { return ((Number) map.getOrDefault(key, 0L)).longValue(); }
}

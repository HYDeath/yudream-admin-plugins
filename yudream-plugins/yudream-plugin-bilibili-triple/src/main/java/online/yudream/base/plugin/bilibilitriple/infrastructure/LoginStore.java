package online.yudream.base.plugin.bilibilitriple.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.*;
import online.yudream.base.plugin.bilibilitriple.application.BiliGateway.Session;
import online.yudream.base.plugin.bilibilitriple.risk.BiliFailure;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 玩家同意后长期保存的 B 站登录，只用于自动检测三连。
 * 凭证只进平台的加密保管（AES-256-GCM，每次写入用新的随机数，密钥在服务器环境变量 YUDREAM_CREDENTIAL_KEY）；
 * 普通资料表 logins 里只有公开信息和检测时间，不含凭证。
 */
public final class LoginStore {
    /** @param problem 空串表示可用；否则凭证已经删除，值为原因 */
    public record Login(String userId, String mid, String name, String id, String ticket, long savedAt, long expiresAt,
                        long checkedAt, String policy, String problem) {
        public boolean usable() { return problem.isEmpty(); }
    }
    public enum Key { READY, /** 服务器没有配置密钥 */ MISSING, /** 密钥和保存凭证时用的不是同一个 */ WRONG }
    public static final String EXPIRED = "expired", DAMAGED = "damaged", CLEARED = "cleared";
    private static final String COLLECTION = "logins", PROBE = "login-key-check";
    private static final byte[] PROBE_TEXT = "bilibili-triple login key".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private static final long DAY = 86_400_000L;

    private final PluginDocumentStore docs;
    private final PluginSecretStore secrets;
    private final ObjectMapper mapper;
    private final Clock clock;
    private Key key;
    private long keyCheckedAt;

    public LoginStore(PluginDocumentStore docs, PluginSecretStore secrets, ObjectMapper mapper, Clock clock) {
        this.docs = docs; this.secrets = secrets; this.mapper = mapper; this.clock = clock;
    }

    /** 用一条固定内容的记录验证密钥；一分钟内不重复验证。 */
    public synchronized Key key() {
        if (key == null || clock.millis() - keyCheckedAt >= 60_000) { key = probe(); keyCheckedAt = clock.millis(); }
        return key;
    }
    private Key probe() {
        Optional<byte[]> saved;
        try { saved = secrets.get(PROBE); }
        catch (IllegalStateException unreadable) { return writable() ? Key.WRONG : Key.MISSING; }
        if (saved.isPresent()) return Arrays.equals(PROBE_TEXT, saved.get()) ? Key.READY : Key.WRONG;
        try { secrets.put(PROBE, PROBE_TEXT); return Key.READY; }
        catch (IllegalStateException missing) { return Key.MISSING; }
    }
    private boolean writable() {
        try { secrets.put(PROBE + "-write", PROBE_TEXT); secrets.delete(PROBE + "-write"); return true; }
        catch (IllegalStateException missing) { return false; }
    }
    /** 给管理员看的说明；正常时为空。 */
    public String keyProblem() {
        return switch (key()) {
            case READY -> "";
            case MISSING -> "服务器没有配置加密密钥 YUDREAM_CREDENTIAL_KEY，B 站扫码和自动检测已停用";
            case WRONG -> "加密密钥和保存 B 站登录时用的不一致，自动检测已停用；请恢复原来的 YUDREAM_CREDENTIAL_KEY，或清空已保存的登录让玩家重新扫码";
        };
    }

    public Optional<Login> find(String userId) { return docs.findById(COLLECTION, userId).map(LoginStore::read); }

    /** 同一官网账号只留一份；换号时新凭证直接覆盖旧凭证。 */
    public synchronized Login save(String userId, Session session, String ticket) {
        if (key() != Key.READY) throw unavailable();
        long now = clock.millis();
        try { secrets.put(ref(userId), mapper.writeValueAsBytes(session)); }
        catch (java.io.IOException | IllegalStateException e) { throw unavailable(); }
        var login = new Login(userId, session.mid(), session.name(), UUID.randomUUID().toString(), ticket, now, expiry(session.sessdata(), now), 0, "", "");
        try { write(login); }
        catch (RuntimeException e) { secrets.delete(ref(userId)); throw e; }
        return login;
    }

    /** 读出凭证；数据被改动或损坏时当场删除并返回空。密钥有问题时抛出异常、保留数据，等管理员恢复密钥。 */
    public synchronized Optional<Session> session(Login login) {
        if (!login.usable()) return Optional.empty();
        if (key() != Key.READY) throw unavailable();
        try {
            var bytes = secrets.get(ref(login.userId()));
            if (bytes.isPresent()) {
                Session session = mapper.readValue(bytes.get(), Session.class);
                if (login.mid().equals(session.mid()) && !session.sessdata().isBlank()) return Optional.of(session);
            }
        } catch (java.io.IOException | IllegalStateException | IllegalArgumentException | NullPointerException damaged) {
            // 刚好这时密钥出问题就不能当成单条损坏来删
            key = null;
            if (key() != Key.READY) throw unavailable();
        }
        invalidate(login, DAMAGED);
        return Optional.empty();
    }

    /** 删除凭证，留下原因用来提醒玩家重新扫码。登录已被换掉或解绑时不动。 */
    public synchronized void invalidate(Login login, String problem) {
        var now = find(login.userId()).filter(current -> current.id().equals(login.id()) && current.usable());
        if (now.isEmpty()) return;
        secrets.delete(ref(login.userId()));
        var old = now.get();
        write(new Login(old.userId(), old.mid(), old.name(), old.id(), "", old.savedAt(), old.expiresAt(), old.checkedAt(), old.policy(), problem));
    }
    public synchronized void touch(Login login, long checkedAt, String policy) {
        find(login.userId()).filter(current -> current.id().equals(login.id()) && current.usable()).ifPresent(old ->
                write(new Login(old.userId(), old.mid(), old.name(), old.id(), old.ticket(), old.savedAt(), old.expiresAt(), checkedAt, policy, "")));
    }
    /** 解绑：凭证和资料都删掉。 */
    public synchronized void forget(String userId) { secrets.delete(ref(userId)); docs.delete(COLLECTION, userId); }

    /** 清掉已过期、但玩家一直没回来的凭证。 */
    public int purge() { return each(login -> login.expiresAt() <= clock.millis(), EXPIRED); }
    /** 管理员清空全部凭证，同时按当前密钥重新开始。 */
    public synchronized int clear() {
        int count = each(login -> true, CLEARED);
        secrets.delete(PROBE); key = null;
        return count;
    }
    private int each(java.util.function.Predicate<Login> match, String problem) {
        var found = new ArrayList<Login>();
        for (int page = 1; ; page++) {
            var rows = docs.findAll(COLLECTION, page, 500);
            rows.stream().map(LoginStore::read).filter(Login::usable).filter(match).forEach(found::add);
            if (rows.size() < 500) break;
        }
        found.forEach(login -> invalidate(login, problem));
        return found.size();
    }

    /** SESSDATA 第二段是到期时间；读不出来时按 180 天算。 */
    static long expiry(String sessdata, long now) {
        String[] parts = sessdata.split("(?i)%2C|,");
        if (parts.length >= 2 && parts[1].matches("[0-9]{10}")) {
            long at = Long.parseLong(parts[1]) * 1000;
            if (at > now && at < now + 400 * DAY) return at;
        }
        return now + 180 * DAY;
    }
    private static BiliFailure unavailable() { return new BiliFailure("credential_key", 503, "官网暂时不能读取或保存 B 站登录，请联系管理员", 0); }
    private static String ref(String userId) { return "login-" + userId; }
    private void write(Login login) {
        docs.save(COLLECTION, login.userId(), Map.of("userId", login.userId(), "mid", login.mid(), "name", login.name(), "loginId", login.id(), "ticket", login.ticket(),
                "savedAt", login.savedAt(), "expiresAt", login.expiresAt(), "checkedAt", login.checkedAt(), "policy", login.policy(), "problem", login.problem()));
    }
    private static Login read(Map<String, Object> row) {
        return new Login(text(row, "userId"), text(row, "mid"), text(row, "name"), text(row, "loginId"), text(row, "ticket"),
                number(row, "savedAt"), number(row, "expiresAt"), number(row, "checkedAt"), text(row, "policy"), text(row, "problem"));
    }
    private static String text(Map<String, Object> row, String key) { return String.valueOf(row.getOrDefault(key, "")); }
    private static long number(Map<String, Object> row, String key) { return row.get(key) instanceof Number n ? n.longValue() : 0; }
}

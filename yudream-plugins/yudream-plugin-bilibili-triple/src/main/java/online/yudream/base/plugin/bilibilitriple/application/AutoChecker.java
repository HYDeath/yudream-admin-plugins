package online.yudream.base.plugin.bilibilitriple.application;

import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import online.yudream.base.plugin.bilibilitriple.infrastructure.LoginStore;
import online.yudream.base.plugin.bilibilitriple.infrastructure.UidRegistry;
import online.yudream.base.plugin.bilibilitriple.risk.BiliFailure;

/**
 * 进服自动检测三连。很多人同时进服时单线程排队、隔几秒查一个；只查还没领过的视频，
 * 每人隔几小时才查一次（换了宣传视频会立即再查一次）。被 B 站限制时清空队列，等下次进服。
 */
public final class AutoChecker implements AutoCloseable {
    /** 已排队 / 不用查 / 没保存过登录 / 要重新扫码 / 官网密钥有问题 */
    public static final String QUEUED = "queued", QUIET = "", NONE = "none", RESCAN = "rescan", UNAVAILABLE = "unavailable";
    private static final int CAPACITY = 500;
    interface Recorder { void complete(String userId, String mid, String bvid); }

    private final SettingsService settings;
    private final BiliGateway gateway;
    private final LoginStore logins;
    private final UidRegistry uids;
    private final Clock clock;
    private final Recorder recorder;
    private final Runnable purge;
    private final Map<String, List<String>> queue = new LinkedHashMap<>();
    private final Map<String, Long> expired = new ConcurrentHashMap<>();
    /** 已经提醒过管理员的视频；重启后重新提醒。 */
    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    private ScheduledExecutorService worker;
    private long nextRunAt, nextPurgeAt;

    AutoChecker(SettingsService settings, BiliGateway gateway, LoginStore logins, UidRegistry uids, Clock clock, Recorder recorder, Runnable purge) {
        this.settings = settings; this.gateway = gateway; this.logins = logins; this.uids = uids; this.clock = clock; this.recorder = recorder; this.purge = purge;
    }

    public synchronized void start() {
        worker = Executors.newSingleThreadScheduledExecutor(task -> { var thread = new Thread(task, "bilibili-auto-check"); thread.setDaemon(true); return thread; });
        worker.scheduleWithFixedDelay(this::tick, 5, 1, TimeUnit.SECONDS);
    }
    private void tick() {
        try {
            if (clock.millis() >= nextPurgeAt) { nextPurgeAt = clock.millis() + 86_400_000L; purge.run(); }
            if (clock.millis() < nextRunAt || !runNext()) return;
            nextRunAt = clock.millis() + settings.number("autoCheckGapSeconds") * 1000L + ThreadLocalRandom.current().nextLong(1000);
        } catch (RuntimeException e) { System.getLogger("bilibili-triple").log(System.Logger.Level.WARNING, "自动检测出错：" + e.getClass().getSimpleName()); }
    }

    /** @param bvids 这个玩家还没领过的视频 */
    public String request(String userId, List<String> bvids) {
        if (!settings.autoCheck() || bvids.isEmpty()) return QUIET;
        var login = logins.find(userId);
        if (login.isEmpty()) return NONE;
        if (!login.get().usable()) return RESCAN;
        if (logins.key() != LoginStore.Key.READY) return UNAVAILABLE;
        if (!due(login.get())) return QUIET;
        synchronized (queue) {
            if (!queue.containsKey(userId) && queue.size() >= CAPACITY) return QUIET;
            queue.put(userId, List.copyOf(bvids));
        }
        return QUEUED;
    }
    private boolean due(LoginStore.Login login) {
        return clock.millis() - login.checkedAt() >= interval() || !settings.policyKey().equals(login.policy());
    }
    private long interval() { return settings.number("autoCheckHours") * 3_600_000L; }

    /** 处理一个排队的玩家；真的向 B 站发了请求时返回 true。 */
    public boolean runNext() {
        String userId; List<String> bvids;
        synchronized (queue) {
            var first = queue.entrySet().iterator();
            if (!first.hasNext()) return false;
            var job = first.next(); userId = job.getKey(); bvids = job.getValue(); first.remove();
        }
        var login = logins.find(userId).filter(LoginStore.Login::usable).filter(this::due).orElse(null);
        if (login == null || !settings.autoCheck()) return false;
        // UID 已被管理员释放：授权随之作废
        if (!uids.owns(userId, login.mid())) { logins.forget(userId); return false; }
        if (login.expiresAt() <= clock.millis()) { fail(login, LoginStore.EXPIRED); return false; }
        var session = logins.session(login);
        if (session.isEmpty()) { expired.put(userId, clock.millis()); return false; }
        // 先记时间再请求：中途出错或重启也不会对着 B 站反复查
        logins.touch(login, clock.millis(), settings.policyKey());
        try {
            for (String bvid : bvids) {
                if (!settings.bvids().contains(bvid)) continue;
                // 玩家解绑或换了号：立即停手，不再用内存里的旧登录
                if (!current(login)) return true;
                boolean done;
                try { done = gateway.completed(session.get(), bvid, settings.coinsRequired()); }
                catch (BiliFailure e) {
                    // 只有这个视频查不了（例如已被删除）：告诉管理员，继续查别的
                    if (!e.kind().equals(BiliFailure.REJECTED)) throw e;
                    if (warned.add(bvid)) System.getLogger("bilibili-triple").log(System.Logger.Level.WARNING, "宣传视频 " + bvid + " 查不到三连状态：" + e.getMessage() + "。请检查视频是否还在");
                    continue;
                }
                if (!done) continue;
                // 查询期间解绑的，结果作废
                if (!current(login)) return true;
                recorder.complete(userId, login.mid(), bvid);
            }
        } catch (BiliFailure e) {
            switch (e.kind()) {
                case "expired" -> fail(login, LoginStore.EXPIRED);
                case "upstream_risk", "disabled" -> { synchronized (queue) { queue.clear(); } logins.touch(login, login.checkedAt(), login.policy()); }
                // 网络等临时问题：十分钟后再进服可以重查
                default -> logins.touch(login, clock.millis() - interval() + 600_000L, settings.policyKey());
            }
        }
        return true;
    }
    private boolean current(LoginStore.Login login) {
        return logins.find(login.userId()).filter(now -> now.id().equals(login.id()) && now.usable()).isPresent() && uids.owns(login.userId(), login.mid());
    }
    void fail(LoginStore.Login login, String problem) {
        logins.invalidate(login, problem);
        expired.values().removeIf(at -> at < clock.millis() - 3_600_000L);
        expired.put(login.userId(), clock.millis());
    }
    /** 刚发现登录失效的玩家和时间，游戏服据此马上提醒在线的人。 */
    Map<String, Long> recentlyExpired(long since) {
        var out = new HashMap<String, Long>();
        expired.forEach((userId, at) -> { if (at >= since) out.put(userId, at); });
        return out;
    }
    int waiting() { synchronized (queue) { return queue.size(); } }
    @Override public synchronized void close() { if (worker != null) worker.shutdownNow(); synchronized (queue) { queue.clear(); } }
}

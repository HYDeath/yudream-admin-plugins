package online.yudream.base.plugin.bilibilitriple.risk;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import online.yudream.base.plugin.bilibilitriple.application.SettingsService;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** Single outbound lane. A risk response stops all traffic; no immediate retry on another exit. */
public final class UpstreamGuard {
    private final PluginDocumentStore docs;
    private final SettingsService settings;
    private final Clock clock;
    private final Semaphore slot = new Semaphore(1, true);
    private volatile long nextAt;
    private volatile boolean closed;
    public UpstreamGuard(PluginDocumentStore docs, SettingsService settings, Clock clock) { this.docs = docs; this.settings = settings; this.clock = clock; }
    public <T> T execute(Supplier<T> operation) {
        if (closed) throw new BiliFailure("disabled", 503, "插件已停止", 0);
        ensureReady();
        // 自动检测会占用这条通道，手动扫码和核验排队等一下，不直接报忙
        try { if (!slot.tryAcquire(10, java.util.concurrent.TimeUnit.SECONDS)) throw new BiliFailure("busy", 429, "B站请求处理中，请稍后重试", 3); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new BiliFailure("interrupted", 503, "请求已取消", 0); }
        try {
            ensureReady();
            long delay = nextAt - clock.millis();
            if (delay > 0) Thread.sleep(delay);
            if (closed) throw new BiliFailure("disabled", 503, "插件已停止", 0);
            nextAt = clock.millis() + settings.number("upstreamGapMillis");
            return operation.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BiliFailure("interrupted", 503, "请求已取消", 0);
        } finally { slot.release(); }
    }
    public void risk() {
        Map<String, Object> old = docs.findById("upstream_guard", "global").orElse(Map.of());
        int strikes = ((Number) old.getOrDefault("strikes", 0)).intValue();
        // 上次冷却结束后平稳超过最大冷却时长，重新从初始冷却算起
        long ended = ((Number) old.getOrDefault("blockedUntil", 0L)).longValue();
        if (clock.millis() - ended > settings.number("riskMaxSeconds") * 1000L) strikes = 0;
        long seconds = Math.min(settings.number("riskMaxSeconds"), (long) settings.number("riskBaseSeconds") * (1L << Math.min(strikes, 12)));
        docs.save("upstream_guard", "global", Map.of("strikes", Math.min(13, strikes + 1), "blockedUntil", clock.millis() + seconds * 1000L));
        throw new BiliFailure("upstream_risk", 429, "B站已限制请求，系统进入冷却，请等待后再检测", seconds);
    }
    private void ensureReady() {
        long until = ((Number) docs.findById("upstream_guard", "global").orElse(Map.of()).getOrDefault("blockedUntil", 0L)).longValue();
        if (until > clock.millis()) throw new BiliFailure("upstream_risk", 429, "B站服务正在冷却，请稍后再试", (until - clock.millis() + 999) / 1000);
    }
    public Map<String, Object> state() { return docs.findById("upstream_guard", "global").orElse(Map.of("blockedUntil", 0L, "strikes", 0)); }
    public void close() { closed = true; }
}

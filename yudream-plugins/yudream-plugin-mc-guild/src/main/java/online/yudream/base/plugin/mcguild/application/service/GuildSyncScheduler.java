package online.yudream.base.plugin.mcguild.application.service;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;

/**
 * 定时同步：按配置的周期拉取数据源。
 *
 * <p>周期来自 {@link GuildSettings#syncIntervalMinutes()}，0 表示关闭定时拉取（只允许手动/推送）。
 * 每 30 秒重新读一次配置，改周期不需要重载插件；配置为 0 时该轮直接返回，不产生任何网络请求。</p>
 *
 * <p>启用阶段只调度不执行：首个任务带初始延迟，onEnable 里不做网络 I/O。</p>
 */
public class GuildSyncScheduler implements AutoCloseable {

    private static final long TICK_SECONDS = 30;
    private static final long INITIAL_DELAY_SECONDS = 60;

    private final GuildSettingsService settingsService;
    private final GuildSyncService syncService;
    private volatile long lastRunAt;
    private ScheduledExecutorService executor;

    public GuildSyncScheduler(GuildSettingsService settingsService, GuildSyncService syncService) {
        this.settingsService = settingsService;
        this.syncService = syncService;
    }

    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "mc-guild-sync");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::tickSafely, INITIAL_DELAY_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
    }

    /** 单次 tick：到了周期且配了地址才拉取。 */
    void tick() {
        GuildSettings settings = settingsService.settings();
        int intervalMinutes = settings.syncIntervalMinutes();
        if (intervalMinutes <= 0 || settings.sourceUrl().isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();
        long intervalMillis = intervalMinutes * 60_000L;
        if (lastRunAt > 0 && now - lastRunAt < intervalMillis) {
            return;
        }
        lastRunAt = now;
        syncService.pullQuietly();
    }

    private void tickSafely() {
        try {
            tick();
        } catch (RuntimeException | LinkageError ignored) {
            // 周期任务一旦抛 Error 会被调度器取消，因此这里必须兜住所有非受检类型
        }
    }

    @Override
    public synchronized void close() {
        if (executor == null) {
            return;
        }
        executor.shutdownNow();
        executor = null;
    }
}

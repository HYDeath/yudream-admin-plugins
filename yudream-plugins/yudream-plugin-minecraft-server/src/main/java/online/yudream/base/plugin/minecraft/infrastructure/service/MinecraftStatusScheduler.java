package online.yudream.base.plugin.minecraft.infrastructure.service;

import online.yudream.base.plugin.minecraft.application.service.MinecraftServerAppService;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class MinecraftStatusScheduler implements AutoCloseable {

    private static final long INITIAL_DELAY_SECONDS = 30;
    private static final long REFRESH_INTERVAL_MINUTES = 1;

    private final MinecraftServerAppService appService;
    private ScheduledExecutorService executor;

    public MinecraftStatusScheduler(MinecraftServerAppService appService) {
        this.appService = appService;
    }

    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "minecraft-status-refresh");
            thread.setDaemon(true);
            return thread;
        });
        // 单位统一用秒：此前首参也按 MINUTES 解释，插件每次（重）加载后要 30 分钟才第一次探测，线路状态长期过期。
        executor.scheduleWithFixedDelay(this::refreshSafely, INITIAL_DELAY_SECONDS,
                TimeUnit.MINUTES.toSeconds(REFRESH_INTERVAL_MINUTES), TimeUnit.SECONDS);
    }

    @Override
    public synchronized void close() {
        if (executor == null) {
            return;
        }
        executor.shutdownNow();
        executor = null;
    }

    private void refreshSafely() {
        try {
            appService.refreshEnabledServers();
        } catch (RuntimeException | LinkageError ignored) {
            // 周期任务抛出未捕获异常会被执行器永久取消；任何单次失败都只跳过这一轮
        }
    }
}

package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Admin-only QR login projection; credentials stay in the host rendering service. */
public final class MediaPlatformSessionService {
    private final FrameworkServices framework;
    public MediaPlatformSessionService(FrameworkServices framework) { this.framework = framework; }
    public Map<String, Object> execute(String platform, String operation) {
        if (platform == null || !Set.of("bilibili", "douyin").contains(platform)
                || operation == null || !Set.of("status", "start", "cancel", "clear").contains(operation)) throw new IllegalArgumentException("不支持的平台登录操作");
        var pending = framework.render().platformSession(platform, operation).toCompletableFuture();
        try {
            var session = pending.get(60, TimeUnit.SECONDS);
            if (session == null) throw new IllegalArgumentException("平台登录未返回状态");
            var result = new LinkedHashMap<String, Object>();
            result.put("platform", session.platform()); result.put("status", session.status()); result.put("message", session.message()); result.put("expiresAt", session.expiresAt());
            if (session.screenshot() != null) result.put("screenshotUrl", "data:" + session.screenshot().contentType() + ";base64," + Base64.getEncoder().encodeToString(session.screenshot().content()));
            return result;
        } catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalArgumentException("平台登录操作已取消"); }
        catch (java.util.concurrent.ExecutionException error) {
            Throwable cause = error.getCause();
            throw new IllegalArgumentException("平台登录操作失败：" + (cause == null || cause.getMessage() == null ? "请检查消息渲染服务并升级宿主至 1.17.0" : cause.getMessage()));
        } catch (java.util.concurrent.TimeoutException error) { throw new IllegalArgumentException("平台登录操作超时，请稍后检查登录结果"); }
        finally { if (!pending.isDone()) pending.cancel(true); }
    }
}

package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.render.PluginPlatformSession;
import online.yudream.base.plugin.spi.system.render.PluginRenderService;
import online.yudream.base.plugin.spi.system.render.PluginRenderedImage;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class MediaPlatformSessionServiceTest {
    private static FrameworkServices framework(PluginRenderService renderer) {
        return (FrameworkServices) Proxy.newProxyInstance(FrameworkServices.class.getClassLoader(), new Class<?>[]{FrameworkServices.class},
                (proxy, method, args) -> { assertEquals("render", method.getName()); return renderer; });
    }
    private static PluginRenderService renderer(java.lang.reflect.InvocationHandler handler) {
        return (PluginRenderService) Proxy.newProxyInstance(PluginRenderService.class.getClassLoader(), new Class<?>[]{PluginRenderService.class}, handler);
    }

    @Test void onlyFixedPlatformOperationsReachHostAndQrIsProjectedWithoutCredentials() {
        var called = new AtomicReference<List<Object>>();
        var service = new MediaPlatformSessionService(framework(renderer((proxy, method, args) -> {
            called.set(List.of(args));
            return CompletableFuture.completedFuture(new PluginPlatformSession("bilibili", "PENDING", "请扫码", 123,
                    new PluginRenderedImage("image/png", new byte[]{1, 2, 3}, 100, 100)));
        })));
        var result = service.execute("bilibili", "start");
        assertEquals(List.of("bilibili", "start"), called.get());
        assertEquals("data:image/png;base64,AQID", result.get("screenshotUrl"));
        assertEquals(java.util.Set.of("platform", "status", "message", "expiresAt", "screenshotUrl"), result.keySet());
        called.set(null);
        assertThrows(IllegalArgumentException.class, () -> service.execute("https://example.com", "start"));
        assertThrows(IllegalArgumentException.class, () -> service.execute("douyin", "cookies"));
        assertNull(called.get());
    }
    @Test void unsupportedOrFailedHostDoesNotLookLikeLoggedOut() {
        var service = new MediaPlatformSessionService(framework(renderer((proxy, method, args) -> CompletableFuture.failedFuture(new UnsupportedOperationException("请升级宿主")))));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.execute("douyin", "status")).getMessage().contains("请升级宿主"));
    }
    @Test void cancellingAdminRequestCancelsPendingHostOperation() {
        var pending = new CompletableFuture<PluginPlatformSession>();
        var service = new MediaPlatformSessionService(framework(renderer((proxy, method, args) -> pending)));
        Thread.currentThread().interrupt();
        try {
            assertThrows(IllegalArgumentException.class, () -> service.execute("bilibili", "status"));
            assertTrue(pending.isCancelled()); assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }
}

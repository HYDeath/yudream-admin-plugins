package online.yudream.plugin.qqbotautomation.infrastructure.media;

import online.yudream.base.plugin.spi.system.render.PluginMediaPage;
import online.yudream.base.plugin.spi.system.render.PluginRenderService;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import static org.junit.jupiter.api.Assertions.*;

class PlatformMediaHttpTest {
    private static final URI PAGE = URI.create("https://www.bilibili.com/video/BV1cPxw6zEGV");
    private static PluginRenderService renderer(BiFunction<String, Boolean, CompletableFuture<PluginMediaPage>> fetch) {
        return (PluginRenderService) Proxy.newProxyInstance(PluginRenderService.class.getClassLoader(), new Class<?>[]{PluginRenderService.class},
                (proxy, method, args) -> fetch.apply((String) args[0], (Boolean) args[1]));
    }
    private static MediaHttp noDirect() { return (uri, ref, max) -> { throw new AssertionError("不应回落直接请求"); }; }

    @Test void publicCommentsUseBoundedAnonymousHttpWithoutExposingSavedSession() {
        var calls = new AtomicInteger();
        var http = new PlatformMediaHttp(renderer((url, browser) -> { throw new AssertionError("评论不走宿主登录态白名单"); }),
                (uri, ref, max) -> { calls.incrementAndGet(); return new MediaHttp.Response(uri, "application/json", "{}".getBytes()); });
        http.get(URI.create("https://www.iesdouyin.com/web/api/v2/comment/list/?aweme_id=123&count=10"), "", 1024);
        http.get(URI.create("https://api.bilibili.com/x/v2/reply/main?type=1&oid=BV1QC3G6DEKX&ps=10"), "", 1024);
        assertEquals(2, calls.get());
    }

    @Test void mobileShareUsesBoundedAnonymousHttpBeforeDesktopSessionAndKeepsBrowserFallback() {
        var calls = new AtomicInteger();
        URI share = URI.create("https://www.iesdouyin.com/share/video/7703211981448183417/?is_lite=1");
        var http = new PlatformMediaHttp(renderer((url, browser) -> {
            calls.incrementAndGet(); assertTrue(browser);
            return CompletableFuture.completedFuture(new PluginMediaPage("hydrated", url, 200, "text/html"));
        }), (uri, ref, max) -> {
            assertEquals(share, uri); assertEquals(4096, max);
            return new MediaHttp.Response(uri, "text/html", "mobile".getBytes());
        });
        assertEquals("mobile", http.get(share, "https://www.douyin.com/", 4096).text());
        assertEquals(0, calls.get(), "公开移动页不应被桌面会话抢先替代");
        assertEquals("hydrated", http.render(URI.create("https://www.douyin.com/video/7703211981448183417"), "", 4096).text());
        assertEquals(1, calls.get());
    }

    @Test void riskControlledHttpUsesBrowserExactlyOnceAndPreservesLandingAddress() {
        List<Boolean> browser = new ArrayList<>();
        var http = new PlatformMediaHttp(renderer((url, render) -> {
            browser.add(render);
            return CompletableFuture.completedFuture(new PluginMediaPage(render ? "作品页面" : "", PAGE.toString(), render ? 200 : 412, "text/html"));
        }), noDirect());
        var response = http.get(URI.create("https://b23.tv/example"), "", 4096);
        assertEquals(PAGE, response.uri()); assertEquals("作品页面", response.text());
        assertEquals(List.of(false, true), browser);
    }
    @Test void persistentRiskControlKeepsFinalAddressAndDoesNotFallBackToAnonymousRequest() {
        var http = new PlatformMediaHttp(renderer((url, browser) -> CompletableFuture.completedFuture(new PluginMediaPage("", PAGE.toString(), 412, "text/html"))), noDirect());
        var error = assertThrows(MediaHttpException.class, () -> http.get(URI.create("https://b23.tv/example"), "", 4096));
        assertEquals(PAGE, error.finalUri()); assertEquals(412, error.status());
    }
    @Test void unsupportedHostRetainsBoundedDirectCompatibility() {
        var http = new PlatformMediaHttp(renderer((url, browser) -> CompletableFuture.failedFuture(new UnsupportedOperationException("older host"))),
                (uri, ref, max) -> new MediaHttp.Response(uri, "text/html", new byte[]{'o', 'k'}));
        assertEquals("ok", http.get(PAGE, "", 4096).text());
    }
    @Test void invalidAddressesAndOversizedResponsesFailWithoutAnonymousFallback() {
        var http = new PlatformMediaHttp(renderer((url, browser) -> CompletableFuture.completedFuture(new PluginMediaPage("too long", PAGE.toString(), 200, "text/html"))), noDirect());
        assertThrows(IllegalArgumentException.class, () -> http.get(URI.create("https://127.0.0.1/private"), "", 4096));
        assertThrows(IllegalArgumentException.class, () -> http.get(PAGE, "", 2));
        var redirect = new PlatformMediaHttp(renderer((url, browser) -> CompletableFuture.completedFuture(new PluginMediaPage("", "https://127.0.0.1/private", 200, "text/html"))), noDirect());
        assertThrows(IllegalArgumentException.class, () -> redirect.get(PAGE, "", 4096));
    }
    @Test void interruptionCancelsHostReadAndDoesNotDownloadAgain() {
        var pending = new CompletableFuture<PluginMediaPage>();
        var http = new PlatformMediaHttp(renderer((url, browser) -> pending), noDirect());
        Thread.currentThread().interrupt();
        try {
            assertThrows(IllegalStateException.class, () -> http.get(PAGE, "", 4096));
            assertTrue(Thread.currentThread().isInterrupted()); assertTrue(pending.isCancelled());
        } finally { Thread.interrupted(); }
    }
}

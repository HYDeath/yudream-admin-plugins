package online.yudream.plugin.qqbotautomation.infrastructure.media;

import online.yudream.base.plugin.spi.system.render.PluginRenderService;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Platform pages use the host's authorized session; large media streams stay bounded and local. */
public final class PlatformMediaHttp implements MediaHttp, AutoCloseable {
    private final PluginRenderService renderer;
    private final MediaHttp direct;
    public PlatformMediaHttp(PluginRenderService renderer) { this(renderer, new BoundedMediaHttp()); }
    PlatformMediaHttp(PluginRenderService renderer, MediaHttp direct) { this.renderer = renderer; this.direct = direct; }
    @Override public Response get(URI uri, String referer, int maxBytes) {
        // 轻量分享页需要移动 UA；宿主的桌面会话会把成功 HTTP 响应降成不含作品的页面壳。
        // 公开分 P 接口尚未进入宿主会话白名单，继续使用有界匿名 HTTP。
        if (mobileShare(uri) || publicComments(uri) || "api.bilibili.com".equalsIgnoreCase(uri.getHost()) && "/x/player/pagelist".equals(uri.getPath()))
            return direct.get(uri, referer, maxBytes);
        Response response;
        try { response = fetch(uri, false, maxBytes); }
        catch (MediaHttpException error) { throw error; }
        catch (IllegalArgumentException error) { throw error; }
        catch (RuntimeException error) {
            if (Thread.currentThread().isInterrupted()) throw error;
            return direct.get(uri, referer, maxBytes);
        }
        return response;
    }
    private static boolean mobileShare(URI uri) {
        return ("iesdouyin.com".equalsIgnoreCase(uri.getHost()) || "www.iesdouyin.com".equalsIgnoreCase(uri.getHost()))
                && uri.getPath().matches("/share/(video|slides)/[0-9]+/?");
    }
    private static boolean publicComments(URI uri) {
        // 当前宿主会话仅开放作品/播放路径。公开评论用已有的有界匿名 HTTP，不取出或复制登录 cookie。
        return "api.bilibili.com".equalsIgnoreCase(uri.getHost()) && "/x/v2/reply/main".equals(uri.getPath())
                || "www.iesdouyin.com".equalsIgnoreCase(uri.getHost()) && "/web/api/v2/comment/list/".equals(uri.getPath());
    }
    @Override public Response render(URI uri, String referer, int maxBytes) { return fetch(uri, true, maxBytes); }
    private Response fetch(URI uri, boolean browser, int maxBytes) {
        BoundedMediaHttp.validate(uri);
        if (renderer == null) throw new IllegalStateException("请启用系统消息渲染能力并升级宿主至 1.17.0");
        var future = renderer.mediaPageFromUrl(uri.toString(), browser).toCompletableFuture();
        try {
            var page = future.get(45, TimeUnit.SECONDS);
            if (page == null || page.body() == null || page.finalUrl() == null) throw new IllegalStateException("平台页面响应不完整");
            URI target = URI.create(page.finalUrl()); BoundedMediaHttp.validate(target);
            if (page.status() != 200) {
                if (!browser && Set.of(403, 412, 429).contains(page.status())) return fetch(uri, true, maxBytes);
                throw new MediaHttpException(target, page.status());
            }
            byte[] bytes = page.body().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > maxBytes) throw new IllegalArgumentException("平台页面超过大小上限");
            return new Response(target, page.contentType() == null ? "text/html" : page.contentType(), bytes);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("媒体任务已取消", error);
        } catch (java.util.concurrent.ExecutionException error) {
            throw new IllegalStateException("平台浏览器读取失败", error.getCause());
        } catch (java.util.concurrent.TimeoutException error) { throw new IllegalStateException("平台浏览器读取超时", error); }
        finally { if (!future.isDone()) future.cancel(true); }
    }
    @Override public void download(URI uri, String referer, long maxBytes, Path target) { direct.download(uri, referer, maxBytes, target); }
    @Override public void close() { if (direct instanceof AutoCloseable closeable) try { closeable.close(); } catch (Exception ignored) { } }
}

package online.yudream.plugin.qqbotautomation.infrastructure.media;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.InetAddress;
import java.net.URI;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 只访问公开平台和媒体 CDN；逐跳检查重定向，下载在响应头和流中双重限制。 */
public final class BoundedMediaHttp implements MediaHttp, AutoCloseable {
    private static final Set<String> DOMAINS = Set.of("bilibili.com", "b23.tv", "bilivideo.com", "bilivideo.cn", "hdslb.com",
            "douyin.com", "iesdouyin.com", "aweme.snssdk.com", "douyinvod.com", "douyinpic.com", "byteimg.com", "ibytedtos.com", "pstatp.com");
    private static final String DESKTOP_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36";
    private static final String MOBILE_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    private final HttpClient client;
    private final Consumer<URI> validator;

    public BoundedMediaHttp() { this(BoundedMediaHttp::validate); }

    // 仅包内测试可注入本地服务校验；生产入口始终逐跳执行平台域名及公网校验。
    BoundedMediaHttp(Consumer<URI> validator) {
        this.validator = validator;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public Response get(URI source, String referer, int maxBytes) {
        return request(source, referer, maxBytes, null);
    }
    @Override
    public void download(URI source, String referer, long maxBytes, Path target) {
        request(source, referer, maxBytes, target);
    }
    private Response request(URI source, String referer, long maxBytes, Path target) {
        URI uri = source;
        for (int redirect = 0; redirect <= 5; redirect++) {
            validator.accept(uri);
            var builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(target == null ? 30 : 90))
                    .header("User-Agent", userAgent(uri))
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .header("Accept", "application/json,text/html,video/mp4,image/*;q=0.9,*/*;q=0.8");
            if (referer != null && !referer.isBlank()) builder.header("Referer", referer);
            var pending = client.sendAsync(builder.GET().build(), info -> {
                if (info.statusCode() != 200) return HttpResponse.BodySubscribers.replacing(new byte[0]);
                long length = info.headers().firstValueAsLong("Content-Length").orElse(-1);
                return new LimitedBody(maxBytes, length, target);
            });
            try {
                var response = pending.get(target == null ? 35 : 95, TimeUnit.SECONDS);
                if (response.statusCode() >= 300 && response.statusCode() < 400) {
                    uri = uri.resolve(response.headers().firstValue("Location").orElseThrow(() -> new IllegalArgumentException("平台跳转缺少目标地址")));
                    if ("space.bilibili.com".equalsIgnoreCase(uri.getHost())) throw new IllegalArgumentException("该 B 站短链指向用户主页，请分享具体的视频作品链接");
                    continue;
                }
                if (response.statusCode() != 200) throw new MediaHttpException(uri, response.statusCode());
                return new Response(uri, response.headers().firstValue("Content-Type").orElse(""), response.body());
            } catch (MediaHttpException error) { throw error; }
            catch (InterruptedException error) { pending.cancel(true); Thread.currentThread().interrupt(); throw new IllegalStateException("媒体任务已取消", error); }
            catch (Exception error) { pending.cancel(true); throw new IllegalStateException("媒体请求失败：" + rootMessage(error), error); }
        }
        throw new IllegalArgumentException("平台链接跳转次数过多");
    }
    static String userAgent(URI uri) {
        String host = uri.getHost();
        // 公开评论 API 会把带浏览器版本却没有对应客户端提示的匿名请求判为 -352；使用普通 HTTP 客户端标识。
        if ("api.bilibili.com".equals(host) && "/x/v2/reply/main".equals(uri.getPath())) return "Mozilla/5.0";
        return "iesdouyin.com".equals(host) || host != null && host.endsWith(".iesdouyin.com") ? MOBILE_AGENT : DESKTOP_AGENT;
    }
    static void validate(URI uri) {
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null || uri.getPort() != -1 && uri.getPort() != 443
                || DOMAINS.stream().noneMatch(domain -> host.equals(domain) || host.endsWith("." + domain)))
            throw new IllegalArgumentException("仅支持平台和媒体 CDN 的 HTTPS 地址");
        try {
            for (var address : InetAddress.getAllByName(host)) {
                byte[] raw = address.getAddress();
                if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                        || address.isSiteLocalAddress() || address.isMulticastAddress()
                        || raw.length == 16 && (raw[0] & 0xfe) == 0xfc
                        || raw.length == 4 && (raw[0] & 255) == 100 && (raw[1] & 0xc0) == 64)
                    throw new IllegalArgumentException("媒体地址不能指向内网");
            }
        } catch (java.net.UnknownHostException error) { throw new IllegalArgumentException("无法解析平台域名", error); }
    }
    private static String rootMessage(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error.getMessage() == null ? "请求超时或网络不可用" : error.getMessage().replaceAll("https?://\\S+", "[媒体地址]");
    }
    public void close() { client.shutdownNow(); }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final long max;
        private final long declared;
        private final ByteArrayOutputStream buffer;
        private OutputStream output;
        private long count;
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private Flow.Subscription subscription;
        LimitedBody(long max, long declared, Path target) {
            this.max = max; this.declared = declared;
            this.buffer = target == null ? new ByteArrayOutputStream() : null;
            try { this.output = target == null ? buffer : Files.newOutputStream(target); }
            catch (java.io.IOException error) { result.completeExceptionally(error); }
            // Cancellation must also close a file when the HTTP exchange ends early.
            result.whenComplete((value, error) -> closeOutput());
        }
        public CompletionStage<byte[]> getBody() { return result; }
        public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            if (result.isDone()) value.cancel();
            else if (declared > max) { value.cancel(); result.completeExceptionally(new IllegalArgumentException("媒体超过发送大小上限")); }
            else value.request(1);
        }
        public void onNext(List<ByteBuffer> chunks) {
            for (var chunk : chunks) {
                if (count + chunk.remaining() > max) {
                    subscription.cancel(); result.completeExceptionally(new IllegalArgumentException("媒体超过发送大小上限")); return;
                }
                byte[] bytes = new byte[chunk.remaining()]; chunk.get(bytes);
                try { output.write(bytes); count += bytes.length; }
                catch (java.io.IOException error) { subscription.cancel(); result.completeExceptionally(error); return; }
            }
            subscription.request(1);
        }
        public void onError(Throwable error) { result.completeExceptionally(error); }
        public void onComplete() { closeOutput(); result.complete(buffer == null ? new byte[0] : buffer.toByteArray()); }
        private void closeOutput() { try { if (output != null) output.close(); } catch (java.io.IOException ignored) { } }
    }
}

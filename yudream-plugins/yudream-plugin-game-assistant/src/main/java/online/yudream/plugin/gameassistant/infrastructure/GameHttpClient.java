package online.yudream.plugin.gameassistant.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

public final class GameHttpClient implements GameJsonClient, AutoCloseable {
    private static final Set<String> HOSTS = Set.of("store.steampowered.com", "api.steampowered.com", "api.xiaoheihe.cn", "store-site-backend-static.ak.epicgames.com");
    private static final Pattern APP_ID = Pattern.compile("(?:^|&)(?:appid|steam_appid)=([1-9][0-9]{0,9})(?:&|$)");
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = new ObjectMapper();

    @Override public JsonNode get(URI uri) {
        if (!"https".equals(uri.getScheme()) || !HOSTS.contains(uri.getHost()) || uri.getRawUserInfo() != null || uri.getPort() != -1)
            throw new IllegalArgumentException("不支持的数据源地址");
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8)).header("User-Agent", "Mozilla/5.0 YuDream-GameAssistant/1.0")
                .header("Accept", "application/json");
        if (uri.getHost().equals("api.xiaoheihe.cn")) {
            var id = APP_ID.matcher(uri.getRawQuery() == null ? "" : uri.getRawQuery());
            request.header("Referer", id.find() ? "https://www.xiaoheihe.cn/app/topic/game/pc/" + id.group(1) : "https://www.xiaoheihe.cn/");
        }
        var response = client.sendAsync(request.GET().build(), ignored -> new LimitedBody());
        try {
            var received = response.get(9, TimeUnit.SECONDS);
            if (received.statusCode() != 200) throw new IllegalStateException("数据源返回 HTTP " + received.statusCode());
            JsonNode data = json.readTree(received.body());
            if (data == null || !data.isContainerNode()) throw new IllegalStateException("数据源未返回有效 JSON");
            return data;
        } catch (InterruptedException error) {
            response.cancel(true); Thread.currentThread().interrupt(); throw new IllegalStateException("查询已取消");
        } catch (TimeoutException error) {
            response.cancel(true); throw new IllegalStateException("数据源查询超时");
        } catch (Exception error) {
            throw new IllegalStateException(error instanceof IllegalStateException ? error.getMessage() : "数据源暂时不可用");
        }
    }

    @Override public void close() { client.shutdownNow(); }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private static final int LIMIT = 2 * 1024 * 1024;
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        @Override public CompletionStage<byte[]> getBody() { return body; }
        @Override public void onSubscribe(Flow.Subscription value) { subscription = value; value.request(1); }
        @Override public void onNext(List<ByteBuffer> chunks) {
            for (ByteBuffer buffer : chunks) {
                if (buffer.remaining() > LIMIT - bytes.size()) {
                    subscription.cancel(); body.completeExceptionally(new IllegalStateException("数据源响应过大")); return;
                }
                byte[] chunk = new byte[buffer.remaining()]; buffer.get(chunk); bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { body.completeExceptionally(error); }
        @Override public void onComplete() { body.complete(bytes.toByteArray()); }
    }
}

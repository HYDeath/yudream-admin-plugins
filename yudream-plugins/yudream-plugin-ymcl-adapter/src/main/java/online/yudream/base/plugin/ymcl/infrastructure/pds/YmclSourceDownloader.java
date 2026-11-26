package online.yudream.base.plugin.ymcl.infrastructure.pds;

import online.yudream.base.plugin.ymcl.domain.storage.YmclMirrorSourceReader;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 外部 mrpack 引用只允许指定 HTTPS 域名；每一跳重定向都重新检查。 */
public final class YmclSourceDownloader implements YmclMirrorSourceReader {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Set<String> hosts;
    private final long maxBytes;

    public YmclSourceDownloader(Set<String> hosts, long maxBytes) {
        this.hosts = hosts;
        this.maxBytes = maxBytes;
    }

    void validate(URI uri) throws IOException {
        String host = uri.getHost();
        if (!"https".equals(uri.getScheme()) || host == null || uri.getUserInfo() != null
                || uri.getFragment() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                || uri.toString().length() > 8192 || !hosts.contains(host.toLowerCase(Locale.ROOT))) {
            throw new IOException("source_not_allowed");
        }
        for (InetAddress address : InetAddress.getAllByName(host)) {
            if (!publicAddress(address)) throw new IOException("source_not_public");
        }
    }

    static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        if (bytes.length == 16) return (bytes[0] & 0xe0) == 0x20; // 仅全球单播 2000::/3
        int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
        return a != 0 && a != 127 && a < 224 && a != 10
                && !(a == 100 && b >= 64 && b <= 127) && !(a == 169 && b == 254)
                && !(a == 172 && b >= 16 && b <= 31) && !(a == 192 && b == 168)
                && !(a == 192 && b == 0) && !(a == 192 && b == 2)
                && !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
                && !(a == 203 && b == 0 && c == 113);
    }

    @Override
    public void download(String sha512, long expectedSize, List<String> sources, Path destination)
            throws IOException, InterruptedException {
        downloadVerified(sha512, null, expectedSize, sources, destination);
    }

    @Override
    public void downloadVerified(String sha512, String sha1, long expectedSize, List<String> sources, Path destination)
            throws IOException, InterruptedException {
        if (expectedSize < 0 || expectedSize > maxBytes) throw new IOException("object_too_large");
        if ((sha512 == null || !sha512.matches("[a-f0-9]{128}"))
                && (sha1 == null || !sha1.matches("[a-f0-9]{40}"))) throw new IOException("source_hash_missing");
        IOException last = new IOException("source_missing");
        for (String source : sources) {
            try {
                URI uri = URI.create(source);
                for (int hop = 0; hop <= 5; hop++) {
                    validate(uri);
                    HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5))
                            .header("User-Agent", "YuDream-YMCL-Mirror/1.0").GET().build();
                    var pending = http.sendAsync(request, info -> {
                        if (info.statusCode() == 200) return limited(HttpResponse.BodySubscribers.ofFile(destination,
                                java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING), maxBytes);
                        return limited(HttpResponse.BodySubscribers.mapping(
                                HttpResponse.BodySubscribers.ofByteArray(), ignored -> (Path) null), 65536);
                    });
                    HttpResponse<Path> response;
                    try {
                        response = pending.get(5, TimeUnit.MINUTES);
                    } catch (ExecutionException e) {
                        throw new IOException("source_read_failed");
                    } catch (TimeoutException e) {
                        pending.cancel(true);
                        throw new IOException("source_timeout");
                    } catch (InterruptedException e) {
                        pending.cancel(true);
                        throw e;
                    }
                    if (Set.of(301, 302, 303, 307, 308).contains(response.statusCode())) {
                        String location = response.headers().firstValue("Location").orElseThrow(
                                () -> new IOException("source_redirect_missing"));
                        uri = uri.resolve(location);
                        continue;
                    }
                    if (response.statusCode() != 200) throw new IOException("source_http_" + response.statusCode());
                    if (expectedSize > 0 && Files.size(destination) != expectedSize) throw new IOException("source_size_mismatch");
                    MessageDigest digest = MessageDigest.getInstance(sha512 == null ? "SHA-1" : "SHA-512");
                    try (var input = Files.newInputStream(destination)) {
                        byte[] bytes = new byte[65536];
                        int n;
                        while ((n = input.read(bytes)) != -1) digest.update(bytes, 0, n);
                    }
                    if (!(sha512 == null ? sha1 : sha512).equals(HexFormat.of().formatHex(digest.digest()))) {
                        throw new IOException("source_hash_mismatch");
                    }
                    return;
                }
                throw new IOException("source_redirect_limit");
            } catch (IOException e) {
                last = e;
            } catch (IllegalArgumentException | java.security.NoSuchAlgorithmException e) {
                last = new IOException("source_invalid");
            }
        }
        throw last;
    }

    static <T> HttpResponse.BodySubscriber<T> limited(HttpResponse.BodySubscriber<T> sink, long limit) {
        return new HttpResponse.BodySubscriber<>() {
            private Flow.Subscription subscription;
            private long length;
            private boolean done;
            public CompletionStage<T> getBody() { return sink.getBody(); }
            public void onSubscribe(Flow.Subscription value) { subscription = value; sink.onSubscribe(value); }
            public void onNext(List<ByteBuffer> buffers) {
                if (done) return;
                for (ByteBuffer buffer : buffers) length += buffer.remaining();
                if (length > limit) {
                    done = true;
                    subscription.cancel();
                    sink.onError(new IOException("object_too_large"));
                } else sink.onNext(buffers);
            }
            public void onError(Throwable error) { if (!done) { done = true; sink.onError(error); } }
            public void onComplete() { if (!done) { done = true; sink.onComplete(); } }
        };
    }

    @Override
    public void close() { http.shutdownNow(); }
}

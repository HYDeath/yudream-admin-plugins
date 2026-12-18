package online.yudream.base.plugin.bilibilitriple.application;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 头像、视频封面与标题。图片由服务端取回压缩过的小图并落库，以 data URI 交给页面：
 * 浏览器不直接请求 B 站，不受防盗链影响。取不到就返回空，由页面显示占位图。
 */
public final class MediaCache implements AutoCloseable {
    static final String AVATAR = "@96w_96h_1c.jpg", COVER = "@392w_220h_1c.jpg";
    private static final long INFO_TTL = 24 * 3600_000L, RETRY = 10 * 60_000L;
    private final PluginDocumentStore docs;
    private final BiliGateway gateway;
    private final Clock clock;
    private final ExecutorService worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(200),
            task -> { Thread thread = new Thread(task, "bilibili-media"); thread.setDaemon(true); return thread; });
    private final Map<String, Future<?>> running = new ConcurrentHashMap<>();
    private final Map<String, Long> failed = new ConcurrentHashMap<>();
    private final Map<String, String> recent = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) { return size() > 300; }
    });

    public MediaCache(PluginDocumentStore docs, BiliGateway gateway, Clock clock) { this.docs = docs; this.gateway = gateway; this.clock = clock; }

    /** 已缓存的头像；还没有时在后台取，本次返回空。 */
    public String avatar(String face) { return image(face, AVATAR); }

    private String image(String source, String size) {
        String url = allowed(source, size);
        if (url.isEmpty()) return "";
        String id = id(url), hit = recent.get(id);
        if (hit != null) return hit;
        var saved = docs.findById("media", id);
        if (saved.isPresent()) { String data = String.valueOf(saved.get().get("data")); recent.put(id, data); return data; }
        start(id, () -> {
            var image = gateway.image(url);
            if (image == null || !image.type().matches("image/(jpeg|png|webp|gif|avif)") || image.bytes().length == 0) throw new IllegalStateException("image");
            String data = "data:" + image.type() + ";base64," + Base64.getEncoder().encodeToString(image.bytes());
            docs.save("media", id, Map.of("data", data, "at", clock.millis()));
            recent.put(id, data);
        });
        return "";
    }

    /** 审核视频的标题、UP 主与封面；第一次打开时最多等几秒，取不到时标题为空，由页面显示 BV 号。 */
    public List<Map<String,Object>> videos(List<String> bvids) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (String bvid : bvids) {
            var info = docs.findById("video_info", bvid);
            if (info.isEmpty() || clock.millis() - ((Number) info.get().getOrDefault("at", 0L)).longValue() > INFO_TTL) {
                start("info-" + bvid, () -> {
                    var video = gateway.info(bvid);
                    docs.save("video_info", bvid, Map.of("title", video.title(), "owner", video.owner(), "cover", video.cover(), "at", clock.millis()));
                });
                if (info.isEmpty()) await("info-" + bvid, deadline);
            }
        }
        List<Map<String,Object>> out = new ArrayList<>();
        for (String bvid : bvids) {
            var info = docs.findById("video_info", bvid).orElse(Map.of());
            String source = String.valueOf(info.getOrDefault("cover", "")), cover = image(source, COVER);
            if (cover.isEmpty() && !allowed(source, COVER).isEmpty()) { await(id(allowed(source, COVER)), deadline); cover = image(source, COVER); }
            out.add(Map.of("bvid", bvid, "url", "https://www.bilibili.com/video/" + bvid, "title", info.getOrDefault("title", ""),
                    "owner", info.getOrDefault("owner", ""), "cover", cover));
        }
        return out;
    }

    private void start(String key, Runnable task) {
        Long at = failed.get(key);
        if (at != null && clock.millis() - at < RETRY) return;
        running.computeIfAbsent(key, ignored -> {
            try {
                return worker.submit(() -> {
                    try { task.run(); failed.remove(key); }
                    catch (RuntimeException error) { if (failed.size() > 2000) failed.clear(); failed.put(key, clock.millis()); }
                    finally { running.remove(key); }
                });
            } catch (RejectedExecutionException error) { return null; }
        });
    }
    private void await(String key, long deadline) {
        Future<?> task = running.get(key);
        if (task == null) return;
        try { task.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        catch (ExecutionException | TimeoutException | CancellationException ignored) { }
    }

    /** 只取 B 站图片域名下的 https 图片，并指定缩略图尺寸；其余一律不请求。 */
    static String allowed(String source, String size) {
        if (source == null || source.isBlank() || source.length() > 500) return "";
        String url = source.startsWith("//") ? "https:" + source : source.startsWith("http://") ? "https://" + source.substring(7) : source;
        try {
            URI uri = URI.create(url);
            String host = uri.getRawAuthority(), path = uri.getRawPath();
            if (!"https".equals(uri.getScheme()) || host == null || !host.matches("[a-z0-9-]{1,40}\\.hdslb\\.com") || path == null
                    || !path.matches("/bfs/[A-Za-z0-9/_.@-]{1,300}") || path.contains("..")) return "";
            return "https://" + host + path.split("@", 2)[0] + size;
        } catch (IllegalArgumentException error) { return ""; }
    }
    private static String id(String url) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(url.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
    @Override public void close() { worker.shutdownNow(); }
}

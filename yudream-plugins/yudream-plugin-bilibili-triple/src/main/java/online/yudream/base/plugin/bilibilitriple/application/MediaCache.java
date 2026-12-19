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
    private static final long INFO_TTL = 24 * 3600_000L, RETRY = 10 * 60_000L, INFO_RETRY = 6 * 3600_000L;
    private static final int MAX_COVER = 300_000;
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
    /** 本人查看时用：第一次取头像最多等 2 秒，免得刚核验完头像是空的。 */
    public String avatarSoon(String face) {
        String data = avatar(face);
        if (!data.isEmpty() || allowed(face, AVATAR).isEmpty()) return data;
        await(id(allowed(face, AVATAR)), System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
        return avatar(face);
    }

    private String image(String source, String size) {
        String url = allowed(source, size);
        if (url.isEmpty()) return "";
        String id = id(url), hit = recent.get(id);
        if (hit != null) return hit;
        var saved = docs.findById("media", id);
        if (saved.isPresent()) { String data = String.valueOf(saved.get().get("data")); recent.put(id, data); return data; }
        start(id, RETRY, () -> {
            var image = gateway.image(url);
            if (image == null || !image.type().matches("image/(jpeg|png|webp|gif|avif)") || image.bytes().length == 0) throw new IllegalStateException("image");
            String data = "data:" + image.type() + ";base64," + Base64.getEncoder().encodeToString(image.bytes());
            docs.save("media", id, Map.of("data", data, "at", clock.millis()));
            recent.put(id, data);
        });
        return "";
    }

    /**
     * 审核视频的标题、UP 主与封面。后台填写的优先；没填的向 B 站取一次并缓存，
     * 第一次打开时最多等几秒，取不到时标题为空，由页面显示 BV 号。
     */
    public List<Map<String,Object>> videos(List<String> bvids) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (String bvid : bvids) {
            var manual = docs.findById("video_manual", bvid).orElse(Map.of());
            if (!text(manual, "title").isEmpty() && !text(manual, "cover").isEmpty()) continue;
            var info = docs.findById("video_info", bvid);
            if (info.isEmpty() || clock.millis() - ((Number) info.get().getOrDefault("at", 0L)).longValue() > INFO_TTL) {
                start("info-" + bvid, INFO_RETRY, () -> {
                    var video = gateway.info(bvid);
                    docs.save("video_info", bvid, Map.of("title", video.title(), "owner", video.owner(), "cover", video.cover(), "at", clock.millis()));
                });
                if (info.isEmpty()) await("info-" + bvid, deadline);
            }
        }
        List<Map<String,Object>> out = new ArrayList<>();
        for (String bvid : bvids) {
            Map<String,Object> info = new HashMap<>(docs.findById("video_info", bvid).orElse(Map.of()));
            docs.findById("video_manual", bvid).ifPresent(manual -> { for (String key : List.of("title", "owner", "cover")) if (!text(manual, key).isEmpty()) info.put(key, text(manual, key)); });
            String source = text(info, "cover"), cover = source.startsWith("data:") ? source : image(source, COVER);
            if (cover.isEmpty() && !allowed(source, COVER).isEmpty()) { await(id(allowed(source, COVER)), deadline); cover = image(source, COVER); }
            out.add(Map.of("bvid", bvid, "url", "https://www.bilibili.com/video/" + bvid, "title", text(info, "title"),
                    "owner", text(info, "owner"), "cover", cover));
        }
        return out;
    }

    /** 后台填写的内容与玩家当前看到的效果。 */
    public List<Map<String,Object>> adminVideos(List<String> bvids) {
        return videos(bvids).stream().map(shown -> {
            var manual = docs.findById("video_manual", String.valueOf(shown.get("bvid"))).orElse(Map.of());
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("bvid", shown.get("bvid")); row.put("shown", shown);
            for (String key : List.of("title", "owner", "cover")) row.put(key, text(manual, key));
            return row;
        }).toList();
    }
    /** 保存后台填写的视频信息；留空的项改用自动获取的内容，三项都空即恢复自动。 */
    public void saveVideo(String bvid, String title, String owner, String cover) {
        String name = title == null ? "" : title.trim(), up = owner == null ? "" : owner.trim(), image = cover == null ? "" : cover.trim();
        if (name.length() > 100) throw new IllegalArgumentException("标题最多 100 个字");
        if (up.length() > 40) throw new IllegalArgumentException("UP 主名称最多 40 个字");
        if (image.startsWith("data:")) checkUpload(image);
        else if (!image.isEmpty() && allowed(image, COVER).isEmpty()) throw new IllegalArgumentException("封面地址必须是 B 站图片（hdslb.com），或直接上传图片");
        if (name.isEmpty() && up.isEmpty() && image.isEmpty()) { docs.delete("video_manual", bvid); failed.remove("info-" + bvid); return; }
        if (!image.isEmpty() && !image.startsWith("data:")) failed.remove(id(allowed(image, COVER)));
        docs.save("video_manual", bvid, Map.of("title", name, "owner", up, "cover", image, "at", clock.millis()));
    }
    private static void checkUpload(String data) {
        var match = java.util.regex.Pattern.compile("data:image/(jpeg|png|webp);base64,([A-Za-z0-9+/]+={0,2})").matcher(data.length() > MAX_COVER * 2 ? "" : data);
        if (!match.matches()) throw new IllegalArgumentException("封面只支持 JPG、PNG、WebP，最大 300 KB");
        byte[] bytes = Base64.getDecoder().decode(match.group(2));
        boolean real = switch (match.group(1)) {
            case "jpeg" -> bytes.length > 3 && (bytes[0] & 255) == 0xFF && (bytes[1] & 255) == 0xD8;
            case "png" -> bytes.length > 8 && (bytes[0] & 255) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G';
            default -> bytes.length > 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[8] == 'W' && bytes[9] == 'E';
        };
        if (!real || bytes.length > MAX_COVER) throw new IllegalArgumentException("封面只支持 JPG、PNG、WebP，最大 300 KB");
    }
    private static String text(Map<String,Object> values, String key) { Object value = values.get(key); return value == null ? "" : value.toString(); }

    private void start(String key, long retry, Runnable task) {
        Long at = failed.get(key);
        if (at != null && clock.millis() - at < retry) return;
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

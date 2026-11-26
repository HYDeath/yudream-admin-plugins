package online.yudream.plugin.qqbotautomation.infrastructure.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 公开分享页与平台接口解析。只选带声音的单文件 MP4，不依赖外部解析服务。 */
public final class NativeMediaResolver implements MediaResolver {
    public static final int MAX_VIDEO_BYTES = 200_000_000;
    private static final int MAX_PAGE_BYTES = 4 * 1024 * 1024;
    private static final Set<String> SOURCES = Set.of("b23.tv", "bilibili.com", "www.bilibili.com", "m.bilibili.com", "v.douyin.com", "www.douyin.com", "douyin.com", "www.iesdouyin.com", "iesdouyin.com");
    private static final Pattern LINKS = Pattern.compile("https?://(?:[a-z0-9-]+\\.)*(?:bilibili\\.com|b23\\.tv|douyin\\.com|iesdouyin\\.com)(?::\\d+)?/[^\\s<>\\\"'，。；！？、）)\\]】}]+", Pattern.CASE_INSENSITIVE);
    private static final ObjectMapper JSON = new ObjectMapper();
    private final MediaHttp http;
    private final BilibiliMediaResolver bilibili;
    public NativeMediaResolver(MediaHttp http) { this.http = http; this.bilibili = new BilibiliMediaResolver(http); }
    @Override public List<Comment> comments(Post post) { return new PlatformCommentReader(http).read(post.commentSource()); }

    public static List<String> links(String text) {
        var matcher = LINKS.matcher(text == null ? "" : text.replace("\\/", "/"));
        var values = new java.util.LinkedHashSet<String>();
        while (matcher.find() && values.size() < 3) {
            try { values.add(normalize(matcher.group())); } catch (IllegalArgumentException ignored) { }
        }
        return List.copyOf(values);
    }
    public static String normalize(String value) {
        URI uri = URI.create(value.strip().replaceAll("[.,;!?]+$", ""));
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!SOURCES.contains(host) || uri.getUserInfo() != null || uri.getPort() != -1
                || !List.of("https", "http").contains(uri.getScheme())) throw new IllegalArgumentException("仅支持抖音和 B 站分享链接");
        String query = uri.getRawQuery();
        // 播放分 P 仅保留 p，剥离追踪及分享凭证。
        String part = query == null ? "" : Pattern.compile("(?:^|&)p=([0-9]{1,4})(?:&|$)").matcher(query).results().map(r -> "?p=" + r.group(1)).findFirst().orElse("");
        return "https://" + host + (uri.getRawPath() == null ? "/" : uri.getRawPath()) + part;
    }
    public Post resolve(String source) {
        String normalized = normalize(source);
        URI uri = URI.create(normalized);
        MediaHttpException pageFailure = null;
        if (uri.getHost().equals("b23.tv") || uri.getHost().equals("v.douyin.com")) {
            try { uri = http.get(uri, "", MAX_PAGE_BYTES).uri(); }
            catch (MediaHttpException error) {
                if (!error.allowsPageFallback() || error.finalUri().equals(uri)) throw error;
                uri = error.finalUri();
                pageFailure = error;
            }
            if ("space.bilibili.com".equalsIgnoreCase(uri.getHost()))
                throw new IllegalArgumentException("该 B 站短链指向用户主页，请分享具体的视频作品链接");
            uri = URI.create(normalize(uri.toString()));
        }
        return uri.getHost().contains("bilibili") ? bilibili.resolve(uri, pageFailure) : douyin(uri);
    }
    private Post douyin(URI source) {
        var match = Pattern.compile("/(video|note|slides)/([0-9]+)").matcher(source.getPath());
        if (!match.find()) throw new IllegalArgumentException("抖音链接缺少作品编号，请发送公开作品的分享链接");
        String id = match.group(2);
        URI share = URI.create("https://www.iesdouyin.com/share/" + (match.group(1).equals("video") ? "video" : "slides") + "/" + id + "/?is_lite=1");
        Post result;
        try {
            // 仅在 200 页面缺少作品时重读一次；HTTP 风控直接转浏览器，不重复撞接口。
            for (int attempt = 0; attempt < 2; attempt++) {
                result = parseDouyin(http.get(share, "https://www.douyin.com/", MAX_PAGE_BYTES).text(), id);
                if (result != null) return result;
            }
        } catch (MediaHttpException error) { if (!error.allowsPageFallback()) throw error; }
        // Share HTML can be a shell. Hydrate the canonical work page using the host browser/session once.
        URI canonical = URI.create("https://www.douyin.com/" + match.group(1) + "/" + id);
        try {
            result = parseDouyin(http.render(canonical, "https://www.douyin.com/", MAX_PAGE_BYTES).text(), id);
            if (result != null) return result;
        } catch (RuntimeException error) {
            if (Thread.currentThread().isInterrupted()) throw error;
            throw new IllegalArgumentException("平台页面未提供媒体，浏览器补读失败；请检查渲染服务和平台登录态", error);
        }
        throw new IllegalArgumentException("分享页与浏览器页面均未提供可用媒体，请在媒体任务页检查抖音登录态；也可能遇到平台验证，不能据此判定作品已删除");
    }
    private Post parseDouyin(String html, String id) {
        var states = new ArrayList<JsonNode>();
        var scripts = Pattern.compile("<script[^>]*id=[\"'](?:RENDER_DATA|SIGI_STATE|__NEXT_DATA__|YUDREAM_MEDIA_DATA|__UNIVERSAL_DATA_FOR_REHYDRATION__)[\"'][^>]*>(.*?)</script>", Pattern.DOTALL).matcher(html);
        while (scripts.find()) {
            String body = scripts.group(1).strip();
            if (!body.startsWith("{") && !body.startsWith("[")) body = URLDecoder.decode(body, StandardCharsets.UTF_8);
            try { states.add(json(body)); } catch (RuntimeException ignored) { }
        }
        int marker = html.indexOf("_ROUTER_DATA");
        if (marker >= 0) {
            int open = html.indexOf('{', marker);
            String object = jsonObject(html, open);
            if (object != null) try { states.add(json(object)); } catch (RuntimeException ignored) { }
        }
        for (var state : states) {
            JsonNode item = findItem(state, id, 0);
            if (item == null) continue;
            var assets = new ArrayList<Asset>();
            JsonNode images = item.path("images");
            if (images.isArray() && !images.isEmpty()) {
                for (JsonNode image : images) {
                    String url = firstUrl(image.path("url_list"));
                    if (url == null) url = firstUrl(image.path("display_image").path("url_list"));
                    if (url != null && assets.size() < 5) assets.add(new Asset(secure(url), "image/jpeg", "https://www.douyin.com/"));
                }
                if (!assets.isEmpty()) return new Post(item.path("desc").asText("抖音图文"), assets, images.size() > 5 ? "图文超过 5 张，仅发送前 5 张" : "", new CommentSource("douyin", id));
            }
            JsonNode video = item.path("video");
            String url = firstUrl(video.path("play_addr").path("url_list"));
            if (url == null) url = firstUrl(video.path("play_addr_h264").path("url_list"));
            if (url == null && video.path("bit_rate").isArray()) for (var rate : video.path("bit_rate")) {
                url = firstUrl(rate.path("play_addr").path("url_list"));
                if (url != null) break;
            }
            if (url == null) url = firstUrl(video.path("playApi"));
            if (url != null) {
                return new Post(item.path("desc").asText("抖音视频"), List.of(new Asset(secure(url), "video/mp4", "https://www.douyin.com/")), "", new CommentSource("douyin", id));
            }
        }
        return null;
    }
    private static JsonNode findItem(JsonNode node, String id, int depth) {
        if (node == null || depth > 30) return null;
        String candidate = node.path("aweme_id").asText("");
        if (id.equals(candidate) && (node.has("video") || node.has("images"))) return node;
        if (node.isContainerNode()) for (JsonNode child : node) { var found = findItem(child, id, depth + 1); if (found != null) return found; }
        return null;
    }
    /** 提取脚本赋值中的单个 JSON 对象，正确跳过字符串里的大括号与转义。 */
    static String jsonObject(String text, int start) {
        if (start < 0) return null;
        boolean quoted = false, escape = false; int depth = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) { if (escape) escape = false; else if (c == '\\') escape = true; else if (c == '"') quoted = false; }
            else if (c == '"') quoted = true;
            else if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return text.substring(start, i + 1);
        }
        return null;
    }
    private static String firstUrl(JsonNode node) {
        if (node.isTextual()) return node.asText();
        if (node.isArray()) for (JsonNode value : node) { if (value.isTextual() && !value.asText().isBlank()) return value.asText(); }
        return null;
    }
    private static String secure(String url) { return url.startsWith("http://") ? "https://" + url.substring(7) : url.startsWith("//") ? "https:" + url : url; }
    private static JsonNode json(String text) {
        try { return JSON.readTree(text); } catch (Exception error) { throw new IllegalArgumentException("平台响应不是有效 JSON", error); }
    }
    public Download download(Asset asset, java.nio.file.Path target) {
        http.download(URI.create(asset.url()), asset.referer(), asset.contentType().startsWith("video/") ? MAX_VIDEO_BYTES : 20_000_000, target);
        try (var input = java.nio.file.Files.newInputStream(target)) {
            byte[] bytes = input.readNBytes(12);
            String type = null;
            if (bytes.length >= 12) {
                if (asset.contentType().startsWith("video/")) {
                    if (new String(bytes, 4, 4, StandardCharsets.US_ASCII).equals("ftyp")) type = "video/mp4";
                } else if (bytes[0] == (byte)0xff && bytes[1] == (byte)0xd8) type = "image/jpeg";
                else if (bytes[0] == (byte)0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G') type = "image/png";
                else if (new String(bytes, 0, 6, StandardCharsets.US_ASCII).matches("GIF8[79]a")) type = "image/gif";
                else if (new String(bytes, 0, 4, StandardCharsets.US_ASCII).equals("RIFF") && new String(bytes, 8, 4, StandardCharsets.US_ASCII).equals("WEBP")) type = "image/webp";
            }
            if (type == null) throw new IllegalArgumentException("媒体响应格式不正确，平台可能返回了登录或验证页面");
            return new Download(target, type);
        } catch (java.io.IOException error) { throw new IllegalStateException("读取媒体失败", error); }
    }
}

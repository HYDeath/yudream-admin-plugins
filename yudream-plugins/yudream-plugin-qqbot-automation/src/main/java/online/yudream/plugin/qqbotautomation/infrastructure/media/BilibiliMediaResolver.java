package online.yudream.plugin.qqbotautomation.infrastructure.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.List;
import java.util.regex.Pattern;

/** B站只提供封面与公开介绍，不查询播放地址、视频分片或评论。 */
final class BilibiliMediaResolver {
    private static final String REFERER = "https://www.bilibili.com/";
    private static final Pattern VIDEO_ID = Pattern.compile("/video/(BV[0-9A-Za-z]{10}|(?i:av)[0-9]+)(?:/|$)");
    private static final ObjectMapper JSON = new ObjectMapper();
    private final MediaHttp http;
    BilibiliMediaResolver(MediaHttp http) { this.http = http; }
    MediaResolver.Post resolve(URI source) { return resolve(source, null); }
    MediaResolver.Post resolve(URI source, MediaHttpException ignoredPageFailure) {
        var match = VIDEO_ID.matcher(source.getPath());
        if (!match.find()) throw new IllegalArgumentException("B站链接中没有 BV / av 视频编号");
        String id = match.group(1);
        String query = id.startsWith("BV") ? "bvid=" + id : "aid=" + id.substring(2);
        URI endpoint = URI.create("https://api.bilibili.com/x/web-interface/view?" + query);
        JsonNode result;
        try { result = JSON.readTree(http.get(endpoint, REFERER, 2 * 1024 * 1024).text()); }
        catch (java.io.IOException error) { throw new IllegalStateException("B站公开介绍返回格式不正确", error); }
        if (result.path("code").asInt(-1) != 0 || !result.path("data").isObject())
            throw new IllegalStateException("B站公开介绍不可用：" + result.path("code").asInt(-1));
        JsonNode info = result.path("data");
        String title = info.path("title").asText("B站视频");
        String bvid = info.path("bvid").asText(id);
        String cover = info.path("pic").asText("");
        if (cover.startsWith("//")) cover = "https:" + cover;
        if (cover.isBlank()) throw new IllegalStateException("B站未返回公开封面");
        URI coverUri = URI.create(cover);
        if (!List.of("https", "http").contains(coverUri.getScheme()) || coverUri.getHost() == null)
            throw new IllegalStateException("B站封面地址不正确");
        String intro = info.path("desc").asText("");
        if (intro.length() > 1200) intro = intro.substring(0, 1200) + "…";
        String note = "作者：" + info.path("owner").path("name").asText("未知") + "\n" + intro + "\n" + REFERER + "video/" + bvid;
        return new MediaResolver.Post(title, List.of(new MediaResolver.Asset(cover, "image/jpeg", REFERER)), note);
    }
}

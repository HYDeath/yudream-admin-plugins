package online.yudream.plugin.qqbotautomation.infrastructure.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** 只读取所选公开作品第一页的文字评论，不抓取用户资料或追随楼中楼。 */
final class PlatformCommentReader {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_BYTES = 1024 * 1024;
    private final MediaHttp http;
    PlatformCommentReader(MediaHttp http) { this.http = http; }

    List<MediaResolver.Comment> read(MediaResolver.CommentSource source) {
        if (source == null) return List.of();
        boolean douyin = "douyin".equals(source.platform());
        if (!(douyin ? source.id().matches("[0-9]{1,24}") : "bilibili".equals(source.platform())
                && source.id().matches("(?:[1-9][0-9]{0,23}|BV[0-9A-Za-z]{10})")))
            throw new IllegalArgumentException("评论作品编号无效");
        String url = douyin ? "https://www.iesdouyin.com/web/api/v2/comment/list/?aweme_id=" + source.id() + "&cursor=0&count=10"
                : "https://api.bilibili.com/x/v2/reply/main?type=1&oid=" + source.id() + "&mode=3&next=0&ps=10";
        JsonNode root;
        try { root = JSON.readTree(http.get(URI.create(url), douyin ? "https://www.douyin.com/" : "https://www.bilibili.com/", MAX_BYTES).text()); }
        catch (com.fasterxml.jackson.core.JsonProcessingException error) { throw new IllegalStateException("平台未返回有效评论，可能要求登录或验证", error); }
        if (root == null || !root.isObject()) throw new IllegalStateException("平台未返回有效评论");
        JsonNode status = douyin ? root.path("status_code") : root.path("code");
        int code = status.isObject() ? status.path("StatusCode").asInt(-1) : status.asInt(-1);
        if (code != 0) throw new IllegalStateException("平台评论不可用（code=" + code + "），可能已关闭评论或要求验证");
        JsonNode items = douyin ? root.path("comments") : root.path("data").path("replies");
        // 成功响应中的 null 表示没有可见评论；缺少整个列表字段不能冒充空评论区。
        if (items.isNull()) return List.of();
        if (!items.isArray()) throw new IllegalStateException("平台未提供评论列表");
        var result = new ArrayList<MediaResolver.Comment>();
        var seen = new HashSet<String>();
        for (JsonNode item : items) {
            String workId = item.path(douyin ? "aweme_id" : "oid").asText("");
            if (!workId.isBlank() && !source.id().startsWith("BV") && !source.id().equals(workId)) continue;
            String text = douyin ? item.path("text").asText("") : item.path("content").path("message").asText("");
            if (text.isBlank()) continue;
            String id = item.path(douyin ? "cid" : "rpid").asText("");
            String author = douyin ? item.path("user").path("nickname").asText("抖音用户") : item.path("member").path("uname").asText("B 站用户");
            if (!seen.add(id.isBlank() ? author + "\n" + text : id)) continue;
            result.add(new MediaResolver.Comment(author, text.strip(), Math.max(0, item.path(douyin ? "digg_count" : "like").asLong(0))));
            if (result.size() == 10) break;
        }
        return List.copyOf(result);
    }
}

package online.yudream.plugin.qqbotautomation.infrastructure.media;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PlatformCommentReaderTest {
    private PlatformCommentReader reader(String json) {
        return new PlatformCommentReader((uri, ref, max) -> {
            assertEquals(1024 * 1024, max);
            return new MediaHttp.Response(uri, "application/json", json.getBytes(StandardCharsets.UTF_8));
        });
    }
    @Test void douyinHandlesShareApiStatusObjectAndKeepsOnlyTenDistinctTextCommentsFromSelectedWork() {
        var items = new StringBuilder("{\"status_code\":{\"StatusCode\":0},\"comments\":[");
        items.append("{\"cid\":\"wrong\",\"aweme_id\":\"999\",\"text\":\"别的作品\"},");
        items.append("{\"cid\":\"sticker\",\"text\":\"  \"},");
        items.append("{\"cid\":\"0\",\"text\":\"评论0\",\"user\":{\"nickname\":\"用户\"},\"digg_count\":12},");
        for (int i = 0; i < 13; i++) {
            if (i > 0) items.append(',');
            items.append("{\"cid\":\"").append(i).append("\",\"aweme_id\":\"123\",\"text\":\"评论").append(i).append("\"}");
        }
        var comments = reader(items.append("]}").toString()).read(new MediaResolver.CommentSource("douyin", "123"));
        assertEquals(10, comments.size()); assertEquals("用户", comments.getFirst().author());
        assertEquals("评论0", comments.getFirst().text()); assertEquals(12, comments.getFirst().likes());
        assertEquals("评论9", comments.getLast().text());
    }
    @Test void bilibiliKeepsBvIdentityForPagelistFallbackAndRequestsOnePublicPage() {
        assertEquals("Mozilla/5.0", BoundedMediaHttp.userAgent(java.net.URI.create("https://api.bilibili.com/x/v2/reply/main?oid=BV1QC3G6DEKX")));
        var calls = new AtomicInteger();
        var reader = new PlatformCommentReader((uri, ref, max) -> {
            calls.incrementAndGet();
            assertEquals("api.bilibili.com", uri.getHost()); assertEquals("/x/v2/reply/main", uri.getPath());
            assertTrue(uri.getQuery().contains("oid=BV1QC3G6DEKX")); assertTrue(uri.getQuery().contains("ps=10"));
            assertEquals("https://www.bilibili.com/", ref);
            return new MediaHttp.Response(uri, "application/json", """
                    {"code":0,"data":{"replies":[{"rpid":"9007199254740993","oid":"116981084717124",
                    "member":{"uname":"测试用户"},"content":{"message":"评论正文[笑]"},"like":23}]}}
                    """.getBytes(StandardCharsets.UTF_8));
        });
        var comments = reader.read(new MediaResolver.CommentSource("bilibili", "BV1QC3G6DEKX"));
        assertEquals(1, calls.get()); assertEquals(1, comments.size());
        assertEquals(new MediaResolver.Comment("测试用户", "评论正文[笑]", 23), comments.getFirst());
    }
    @Test void emptyAndClosedCommentSectionsAreDifferentFromBrokenResponses() {
        var source = new MediaResolver.CommentSource("bilibili", "123");
        assertTrue(reader("{\"code\":0,\"data\":{\"replies\":null}}").read(source).isEmpty());
        assertTrue(reader("{\"code\":0,\"data\":{\"replies\":[]}}").read(source).isEmpty());
        assertThrows(IllegalStateException.class, () -> reader("{\"code\":0}").read(source));
        assertThrows(IllegalStateException.class, () -> reader("{\"code\":12002}").read(source));
        assertThrows(IllegalStateException.class, () -> reader("<html>请登录</html>").read(source));
        assertThrows(IllegalStateException.class, () -> reader("").read(source));
    }
    @Test void invalidIdentityIsRejectedWithoutMakingARequest() {
        var reader = new PlatformCommentReader((uri, ref, max) -> { throw new AssertionError("非法编号不能发请求"); });
        assertThrows(IllegalArgumentException.class, () -> reader.read(new MediaResolver.CommentSource("douyin", "123&aweme_id=456")));
        assertThrows(IllegalArgumentException.class, () -> reader.read(new MediaResolver.CommentSource("other", "123")));
        assertTrue(reader.read(null).isEmpty());
    }
    @Test void numericBilibiliIdentityCannotCollectCommentsForAnotherWork() {
        var comments = reader("{\"code\":0,\"data\":{\"replies\":[{\"oid\":\"456\",\"content\":{\"message\":\"错误作品\"}}]}}")
                .read(new MediaResolver.CommentSource("bilibili", "123"));
        assertTrue(comments.isEmpty());
    }
}

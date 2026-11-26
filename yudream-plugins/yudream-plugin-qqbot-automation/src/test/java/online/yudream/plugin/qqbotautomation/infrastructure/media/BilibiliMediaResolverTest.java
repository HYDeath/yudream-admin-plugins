package online.yudream.plugin.qqbotautomation.infrastructure.media;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BilibiliMediaResolverTest {
    private static final String META = """
            {"code":0,"data":{"title":"测试作品","bvid":"BV1cPxw6zEGV","pic":"https://i0.hdslb.com/cover.jpg","desc":"公开介绍","owner":{"name":"作者"},"cid":42}}
            """;
    private static MediaHttp.Response response(URI uri, String text) {
        return new MediaHttp.Response(uri, "application/json", text.getBytes(StandardCharsets.UTF_8));
    }
    @Test void metadataAndCoverNeverRequestPlaybackOrComments() {
        List<URI> calls = new ArrayList<>();
        var resolver = new NativeMediaResolver((uri, ref, max) -> {
            calls.add(uri);
            assertEquals("https://api.bilibili.com/x/web-interface/view?bvid=BV1cPxw6zEGV", uri.toString());
            return response(uri, META);
        });
        var post = resolver.resolve("https://www.bilibili.com/video/BV1cPxw6zEGV?p=2&vd_source=x");
        assertEquals(1, calls.size());
        assertEquals("测试作品", post.title());
        assertEquals("image/jpeg", post.assets().getFirst().contentType());
        assertTrue(post.note().contains("公开介绍"));
        assertTrue(post.note().endsWith("https://www.bilibili.com/video/BV1cPxw6zEGV"));
        assertNull(post.commentSource());
        assertTrue(resolver.comments(post).isEmpty());
        assertEquals(1, calls.size());
    }
    @Test void shortLinkOnlyRedirectsThenRequestsMetadata() {
        List<URI> calls = new ArrayList<>();
        var resolver = new NativeMediaResolver((uri, ref, max) -> {
            calls.add(uri);
            if (uri.getHost().equals("b23.tv")) return response(URI.create("https://www.bilibili.com/video/BV1cPxw6zEGV"), "");
            assertEquals("/x/web-interface/view", uri.getPath());
            return response(uri, META);
        });
        resolver.resolve("https://b23.tv/example");
        assertEquals(2, calls.size());
    }
    @Test void avIdsAndLongDescriptions() {
        var resolver = new BilibiliMediaResolver((uri, ref, max) -> {
            assertEquals("aid=42", uri.getQuery());
            return response(uri, META.replace("公开介绍", "长".repeat(1500)));
        });
        assertTrue(resolver.resolve(URI.create("https://www.bilibili.com/video/av42")).note().length() < 1300);
    }
    @Test void unavailableMetadataFailsWithoutFallback() {
        var resolver = new BilibiliMediaResolver((uri, ref, max) -> response(uri, "{\"code\":-404}"));
        assertThrows(IllegalStateException.class, () -> resolver.resolve(URI.create("https://www.bilibili.com/video/av42")));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(URI.create("https://space.bilibili.com/42")));
    }
}

package online.yudream.plugin.qqbotautomation.infrastructure.media;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class NativeMediaResolverTest {
    @TempDir Path directory;
    private static MediaHttp.Response response(URI uri, String text) {
        return new MediaHttp.Response(uri, "text/html", text.getBytes(StandardCharsets.UTF_8));
    }
    @Test void extractsShareLinksAndPreservesOnlyBilibiliPart() {
        assertEquals(List.of("https://www.bilibili.com/video/BV1kFKG6pEvU?p=2", "https://v.douyin.com/abc/"),
                NativeMediaResolver.links("分享 https:\\/\\/www.bilibili.com/video/BV1kFKG6pEvU?p=2&share=secret，https://v.douyin.com/abc/。"));
        assertThrows(IllegalArgumentException.class, () -> NativeMediaResolver.normalize("https://bilibili.com.attacker.test/video/BV1kFKG6pEvU"));
        assertThrows(IllegalArgumentException.class, () -> BoundedMediaHttp.validate(URI.create("http://www.bilibili.com/video/test")));
        assertThrows(IllegalArgumentException.class, () -> BoundedMediaHttp.validate(URI.create("https://127.0.0.1/test")));
    }
    @Test void profileShortLinksAreExplainedRatherThanTreatedAsMissingVideos() {
        for (boolean blocked : List.of(false, true)) {
            var resolver = new NativeMediaResolver((uri, ref, max) -> {
                URI profile = URI.create("https://space.bilibili.com/691183762");
                if (blocked) throw new MediaHttpException(profile, 412);
                return response(profile, "");
            });
            assertTrue(assertThrows(IllegalArgumentException.class, () -> resolver.resolve("https://b23.tv/8MICaXs")).getMessage().contains("用户主页"));
        }
    }
    @Test void douyinHydratesCanonicalPageAfterShareShellOrRiskControl() {
        for (boolean blocked : List.of(false, true)) {
            var reads = new AtomicInteger();
            MediaHttp http = new MediaHttp() {
                public Response get(URI uri, String ref, int max) {
                    if (uri.getHost().equals("v.douyin.com")) throw new MediaHttpException(URI.create("https://www.douyin.com/video/123"), 412);
                    if (blocked) throw new MediaHttpException(uri, 412);
                    return response(uri, "<html>shell</html>");
                }
                public Response render(URI uri, String ref, int max) {
                    reads.incrementAndGet(); assertEquals("https://www.douyin.com/video/123", uri.toString());
                    return response(uri, "<script id='YUDREAM_MEDIA_DATA'>[{\"aweme_detail\":{\"aweme_id\":\"123\",\"desc\":\"浏览器视频\",\"video\":{\"play_addr_h264\":{\"url_list\":[\"https://www.douyinvod.com/movie.mp4\"]}}}}]</script>");
                }
            };
            assertEquals("浏览器视频", new NativeMediaResolver(http).resolve("https://v.douyin.com/example/").title());
            assertEquals(1, reads.get());
        }
    }
    @Test void unavailableWorksAndUnresolvedShortLinksDoNotTriggerBrowserRetries() {
        var reads = new AtomicInteger();
        MediaHttp http = new MediaHttp() {
            public Response get(URI uri, String ref, int max) { throw new MediaHttpException(uri, uri.getHost().equals("v.douyin.com") ? 412 : 404); }
            public Response render(URI uri, String ref, int max) { reads.incrementAndGet(); throw new AssertionError(); }
        };
        assertThrows(MediaHttpException.class, () -> new NativeMediaResolver(http).resolve("https://www.douyin.com/video/123"));
        assertThrows(MediaHttpException.class, () -> new NativeMediaResolver(http).resolve("https://v.douyin.com/example/"));
        assertEquals(0, reads.get());
    }
    @Test void readsDouyinScriptWithoutAlteringAnimationOrVideoLink() {
        var resolver = new NativeMediaResolver((uri, ref, max) -> response(uri, "<script>window._ROUTER_DATA = {\"loaderData\":{\"item\":{\"aweme_id\":\"123\",\"desc\":\"带有 } 和 \\\\\\\" 的标题\",\"video\":{\"play_addr\":{\"url_list\":[\"https://www.douyin.com/playwm/video\"]}}}}};</script>"));
        var post = resolver.resolve("https://www.douyin.com/video/123");
        assertEquals("https://www.douyin.com/playwm/video", post.assets().getFirst().url());
        assertEquals("{\"key\":\"a } b\"}", NativeMediaResolver.jsonObject("x={\"key\":\"a } b\"};", 2));
    }
    @Test void resolvesProductionDouyinLinkThroughLiteShareWithOfficialPlaybackHost() {
        var resolver = new NativeMediaResolver((uri, ref, max) -> {
            if (uri.getHost().equals("v.douyin.com")) return response(URI.create("https://www.douyin.com/video/7676825846313555449?previous_page=app_code_link"), "");
            assertEquals("https://www.iesdouyin.com/share/video/7676825846313555449/?is_lite=1", uri.toString());
            return response(uri, """
                    <script>window._ROUTER_DATA = {"loaderData":{"video_(id)/page":{"videoInfoRes":{"item_list":[{
                      "aweme_id":"7676825846313555449","desc":"新宿决战",
                      "video":{"play_addr":{"url_list":["https://aweme.snssdk.com/aweme/v1/playwm/?video_id=test&ratio=720p&line=0"]}}
                    }]}}}};</script>
                    """);
        });
        var post = resolver.resolve("https://v.douyin.com/_-NPUxswy1M/");
        assertEquals("新宿决战", post.title());
        assertEquals("https://aweme.snssdk.com/aweme/v1/playwm/?video_id=test&ratio=720p&line=0", post.assets().getFirst().url());
    }
    @Test void retriesDouyinPageOnceWhenFirstResponseHasNoItem() {
        AtomicInteger requests = new AtomicInteger();
        var resolver = new NativeMediaResolver((uri, ref, max) -> response(uri, requests.incrementAndGet() == 1
                ? "<script>window._ROUTER_DATA={\"loaderData\":{\"itemId\":\"123\"}};</script>"
                : "<script>window._ROUTER_DATA={\"aweme_id\":\"123\",\"video\":{\"play_addr\":{\"url_list\":[\"https://aweme.snssdk.com/play\"]}}};</script>"));
        var post = resolver.resolve("https://www.douyin.com/video/123");
        assertEquals("https://aweme.snssdk.com/play", post.assets().getFirst().url());
        assertEquals(2, requests.get());
    }
    @Test void douyinHttpRiskResponseFallsBackToBrowserOnceWithoutRepeatingHttp() {
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger renders = new AtomicInteger();
        var resolver = new NativeMediaResolver(new MediaHttp() {
            public Response get(URI uri, String ref, int max) {
                requests.incrementAndGet(); throw new MediaHttpException(uri, 429);
            }
            public Response render(URI uri, String ref, int max) {
                renders.incrementAndGet(); throw new MediaHttpException(uri, 429);
            }
        });
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve("https://www.douyin.com/video/123"));
        assertEquals(1, requests.get());
        assertEquals(1, renders.get());
    }
    @Test void emptyOrDifferentDouyinItemNeverBecomesSuccessfulMedia() {
        for (String body : List.of("{\"loaderData\":{\"itemId\":\"123\"}}", "{\"aweme_id\":\"456\",\"video\":{\"play_addr\":{\"url_list\":[\"https://aweme.snssdk.com/wrong\"]}}}")) {
            AtomicInteger requests = new AtomicInteger();
            var resolver = new NativeMediaResolver((uri, ref, max) -> {
                requests.incrementAndGet();
                return response(uri, "<script>window._ROUTER_DATA=" + body + ";</script>");
            });
            assertTrue(assertThrows(IllegalArgumentException.class, () -> resolver.resolve("https://www.douyin.com/video/123")).getMessage().contains("未提供可用媒体"));
            assertEquals(3, requests.get(), "两次分享页与一次浏览器读取后停止");
        }
    }
    @Test void rejectsHtmlMediaAndKeepsGifBytes() throws Exception {
        var invalid = new NativeMediaResolver((uri, ref, max) -> response(uri, "<html>verification required</html>"));
        var asset = new MediaResolver.Asset("https://www.douyin.com/example", "video/mp4", "");
        assertThrows(IllegalArgumentException.class, () -> invalid.download(asset, directory.resolve("invalid")));
        byte[] gif = "GIF89a0123456789".getBytes(StandardCharsets.US_ASCII);
        var valid = new NativeMediaResolver((uri, ref, max) -> new MediaHttp.Response(uri, "image/gif", gif));
        var download = valid.download(new MediaResolver.Asset(asset.url(), "image/jpeg", ""), directory.resolve("image"));
        assertEquals("image/gif", download.contentType());
        assertArrayEquals(gif, java.nio.file.Files.readAllBytes(download.path()));
    }
}

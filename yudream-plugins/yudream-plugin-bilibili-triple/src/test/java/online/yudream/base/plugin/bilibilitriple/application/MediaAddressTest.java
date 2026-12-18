package online.yudream.base.plugin.bilibilitriple.application;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MediaAddressTest {
    @Test void onlyBilibiliImageHostsAreFetched() {
        for (String url : new String[]{"https://i0.hdslb.com/bfs/face/a.jpg", "http://i0.hdslb.com/bfs/face/a.jpg", "//i0.hdslb.com/bfs/face/a.jpg@240w.webp"})
            assertEquals("https://i0.hdslb.com/bfs/face/a.jpg" + MediaCache.AVATAR, MediaCache.allowed(url, MediaCache.AVATAR), url);
        for (String url : new String[]{"", null, "https://hdslb.com.evil.test/bfs/a.jpg", "https://evil.test/i0.hdslb.com/bfs/a.jpg", "https://i0.hdslb.com:8443/bfs/a.jpg",
                "https://a@i0.hdslb.com/bfs/a.jpg", "file:///bfs/a.jpg", "https://127.0.0.1/bfs/a.jpg", "https://i0.hdslb.com/bfs/../x.jpg", "https://i0.hdslb.com/other/a.jpg", "https://a.b.hdslb.com/bfs/a.jpg"})
            assertEquals("", MediaCache.allowed(url, MediaCache.AVATAR), String.valueOf(url));
    }
}

package online.yudream.plugin.qqbotautomation.infrastructure.media;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;

/** 有界下载端口，测试可以提供静态平台响应，不放宽生产 URL 白名单。 */
@FunctionalInterface
public interface MediaHttp {
    Response get(URI uri, String referer, int maxBytes);
    /** Browser rendering is optional; static test transports keep their existing behavior. */
    default Response render(URI uri, String referer, int maxBytes) { return get(uri, referer, maxBytes); }
    default void download(URI uri, String referer, long maxBytes, Path target) {
        byte[] data = get(uri, referer, Math.toIntExact(maxBytes)).bytes();
        if (data.length > maxBytes) throw new IllegalArgumentException("媒体超过发送大小上限");
        try { Files.write(target, data); }
        catch (java.io.IOException error) { throw new IllegalStateException("保存媒体失败", error); }
    }
    record Response(URI uri, String contentType, byte[] bytes) {
        public String text() { return new String(bytes, StandardCharsets.UTF_8); }
    }
}

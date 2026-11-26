package online.yudream.base.plugin.ymcl.domain.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;

/** 内容寻址镜像的外部存储边界；凭据和签名 URL 不进入版本清单。 */
public interface YmclRemoteObjectStore extends AutoCloseable {
    record StoredObject(String fileId, long size, String sha1) {}
    record DownloadLink(String url, Instant expiresAt) {}

    StoredObject upload(Path file, String sha512, String sha1, long size) throws IOException, InterruptedException;

    default StoredObject upload(Path file, String sha512, String sha1, long size, String categoryPath)
            throws IOException, InterruptedException {
        return upload(file, sha512, sha1, size);
    }
    DownloadLink downloadLink(String fileId) throws IOException, InterruptedException;

    @Override
    default void close() {}
}

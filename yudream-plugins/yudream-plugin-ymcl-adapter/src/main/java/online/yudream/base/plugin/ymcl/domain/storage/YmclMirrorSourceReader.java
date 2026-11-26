package online.yudream.base.plugin.ymcl.domain.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public interface YmclMirrorSourceReader extends AutoCloseable {
    /** 从可用来源取得完整且匹配 SHA512 的文件；失败时不得发布对象。 */
    void download(String sha512, long expectedSize, List<String> sources, Path destination)
            throws IOException, InterruptedException;

    /** CF 元数据只提供 SHA1；至少有一个可信散列，禁止无校验填充缓存。 */
    default void downloadVerified(String sha512, String sha1, long expectedSize, List<String> sources, Path destination)
            throws IOException, InterruptedException {
        if (sha512 == null) throw new IOException("source_hash_missing");
        download(sha512, expectedSize, sources, destination);
    }

    @Override
    default void close() {}
}

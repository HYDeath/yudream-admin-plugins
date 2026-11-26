package online.yudream.base.plugin.ymcl.domain.resource;

import java.io.IOException;

public interface YmclResourceCatalog extends AutoCloseable {
    YmclResourceMetadata resolve(YmclResourceRequest request) throws IOException, InterruptedException;
    @Override
    default void close() {}
}

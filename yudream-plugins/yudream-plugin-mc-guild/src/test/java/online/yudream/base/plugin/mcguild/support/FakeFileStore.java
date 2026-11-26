package online.yudream.base.plugin.mcguild.support;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;

/** 对象存储的内存假实现。 */
public final class FakeFileStore implements PluginFileStore {

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private final Map<String, String> types = new ConcurrentHashMap<>();

    @Override
    public String put(String objectKey, InputStream inputStream, long contentLength, String contentType) {
        try {
            objects.put(objectKey, inputStream.readAllBytes());
            types.put(objectKey, contentType);
            return objectKey;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public PluginStoredFile get(String objectKey) {
        byte[] data = objects.get(objectKey);
        if (data == null) {
            return null;
        }
        return new PluginStoredFile(objectKey, types.get(objectKey), (long) data.length,
                new ByteArrayInputStream(data));
    }

    @Override
    public void delete(String objectKey) {
        objects.remove(objectKey);
        types.remove(objectKey);
    }

    public boolean contains(String objectKey) {
        return objects.containsKey(objectKey);
    }

    public int size() {
        return objects.size();
    }
}

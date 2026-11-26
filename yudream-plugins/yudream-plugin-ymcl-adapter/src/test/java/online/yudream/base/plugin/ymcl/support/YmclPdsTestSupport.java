package online.yudream.base.plugin.ymcl.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;
import online.yudream.base.plugin.ymcl.domain.storage.YmclRemoteObjectStore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public final class YmclPdsTestSupport {
    public static final ObjectMapper JSON = new ObjectMapper();

    public static String hash(byte[] bytes, String algorithm) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    public static byte[] zip(Map<String, byte[]> members) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new ZipOutputStream(bytes)) {
            for (var entry : members.entrySet()) {
                output.putNextEntry(new ZipEntry(entry.getKey()));
                output.write(entry.getValue());
                output.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    public static Map<String, byte[]> unzip(byte[] bytes) throws IOException {
        var result = new LinkedHashMap<String, byte[]>();
        try (var input = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) result.put(entry.getName(), input.readAllBytes());
        }
        return result;
    }

    public static final class Documents implements PluginDocumentStore {
        private final Map<String, LinkedHashMap<String, Map<String, Object>>> data = new LinkedHashMap<>();
        private Map<String, Object> copy(Map<String, Object> value) { return JSON.convertValue(value, Map.class); }
        public synchronized Map<String, Object> save(String collection, String id, Map<String, Object> value) {
            data.computeIfAbsent(collection, ignored -> new LinkedHashMap<>()).put(id, copy(value));
            return copy(value);
        }
        public synchronized Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(data.getOrDefault(collection, new LinkedHashMap<>()).get(id)).map(this::copy);
        }
        public synchronized List<Map<String, Object>> findAll(String collection, int page, int size) {
            return data.getOrDefault(collection, new LinkedHashMap<>()).values().stream()
                    .skip((long) (page - 1) * size).limit(size).map(this::copy).toList();
        }
        public synchronized List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
            return data.getOrDefault(collection, new LinkedHashMap<>()).values().stream()
                    .filter(row -> java.util.Objects.equals(row.get(field), value))
                    .skip((long) (page - 1) * size).limit(size).map(this::copy).toList();
        }
        public synchronized long count(String collection) { return data.getOrDefault(collection, new LinkedHashMap<>()).size(); }
        public synchronized void delete(String collection, String id) { data.getOrDefault(collection, new LinkedHashMap<>()).remove(id); }
    }

    public static final class FileStore implements PluginFileStore {
        public final Map<String, byte[]> data = new LinkedHashMap<>();
        public String put(String key, InputStream input, long length, String type) {
            try { data.put(key, input.readAllBytes()); return key; }
            catch (IOException e) { throw new IllegalStateException(e); }
        }
        public PluginStoredFile get(String key) {
            byte[] bytes = data.get(key);
            if (bytes == null) throw new IllegalStateException("missing");
            return new PluginStoredFile(key, "application/octet-stream", (long) bytes.length, new ByteArrayInputStream(bytes));
        }
        public void delete(String key) { data.remove(key); }
    }

    public static final class Remote implements YmclRemoteObjectStore {
        public final Map<String, byte[]> data = new LinkedHashMap<>();
        public int uploadCalls;
        public int linkCalls;
        public String categoryPath;
        public boolean failUpload;
        public boolean failLink;
        public boolean closed;
        public StoredObject upload(Path file, String sha512, String sha1, long size) throws IOException {
            uploadCalls++;
            if (failUpload) throw new IOException("PDS.TestUnavailable");
            data.put(sha512, Files.readAllBytes(file));
            return new StoredObject(sha512, size, sha1);
        }
        public StoredObject upload(Path file, String sha512, String sha1, long size, String categoryPath) throws IOException {
            this.categoryPath = categoryPath;
            return upload(file, sha512, sha1, size);
        }
        public DownloadLink downloadLink(String fileId) throws IOException {
            linkCalls++;
            if (failLink) throw new IOException("PDS.TestUnavailable");
            return new DownloadLink("https://test.data.aliyunfile.com/" + fileId + "?signature=temporary", Instant.now().plusSeconds(900));
        }
        public void close() { closed = true; }
    }
}

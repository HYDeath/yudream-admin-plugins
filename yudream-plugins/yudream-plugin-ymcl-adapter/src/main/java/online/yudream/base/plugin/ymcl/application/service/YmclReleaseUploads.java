package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 发布暂存区；所有者来自可信身份，不使用客户端传入的路径、URL 或 ownerId。 */
public final class YmclReleaseUploads {
    public static final int MAX_CHUNK_BYTES = 196608;
    public static final int MAX_FILE_BYTES = 256 * 1024 * 1024;
    private static final String COLLECTION = "ymcl_release_uploads";
    private static final long TTL = 24 * 60 * 60_000L;
    private final PluginDocumentStore documents;
    private final PluginFileStore files;
    private final Clock clock;

    public YmclReleaseUploads(PluginDocumentStore documents, PluginFileStore files) {
        this(documents, files, Clock.systemUTC());
    }

    public YmclReleaseUploads(PluginDocumentStore documents, PluginFileStore files, Clock clock) {
        this.documents = documents;
        this.files = files;
        this.clock = clock;
    }

    public synchronized Map<String, Object> begin(Long owner, String filename, long size, String sha256) {
        if (owner == null) throw new IllegalArgumentException("需要登录");
        if (filename == null || filename.isBlank() || filename.length() > 200
                || filename.chars().anyMatch(ch -> ch < 32 || "/\\".indexOf(ch) >= 0)) throw new IllegalArgumentException("文件名格式错误");
        if (size < 1 || size > MAX_FILE_BYTES) throw new IllegalArgumentException("文件大小必须为 1 字节至 256 MiB");
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("需要小写 SHA-256 摘要");
        int owned = 0, total = 0;
        for (int page = 1; ; page++) {
            var batch = documents.findAll(COLLECTION, page, 200);
            for (var row : batch) {
                if (number(row, "expiresAt") <= clock.millis()) { remove(row); continue; }
                total++;
                if (String.valueOf(owner).equals(row.get("ownerId"))) owned++;
            }
            if (batch.size() < 200) break;
        }
        if (owned >= 4 || total >= 32) throw new IllegalArgumentException("发布暂存区已满，请完成或取消已有上传");
        String id = UUID.randomUUID().toString();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("uploadId", id);
        doc.put("ownerId", String.valueOf(owner));
        doc.put("filename", filename);
        doc.put("totalBytes", size);
        doc.put("sha256", sha256);
        doc.put("receivedBytes", 0);
        doc.put("expiresAt", clock.millis() + TTL);
        documents.save(COLLECTION, id, doc);
        return view(doc);
    }

    public synchronized Map<String, Object> status(Long owner, String id) { return view(owned(owner, id)); }

    public synchronized Map<String, Object> chunk(Long owner, String id, long offset, byte[] bytes) {
        var doc = owned(owner, id);
        long received = number(doc, "receivedBytes");
        if (bytes == null || bytes.length < 1 || bytes.length > MAX_CHUNK_BYTES) throw new IllegalArgumentException("分片大小超限");
        if (offset < 0 || offset > received || offset + bytes.length > number(doc, "totalBytes")) throw new IllegalArgumentException("分片偏移错误，请查询上传进度");
        String key = key(id, offset);
        if (offset < received) {
            try (var input = files.get(key).inputStream()) {
                if (!MessageDigest.isEqual(input.readAllBytes(), bytes)) throw new IllegalArgumentException("重复分片内容不一致");
                return view(doc);
            } catch (IOException | NullPointerException e) { throw new IllegalArgumentException("重复分片不存在"); }
        }
        // 每片固定为 MAX_CHUNK_BYTES，只有最后一片可以更短，恢复无需扫描文件目录。
        if (bytes.length != Math.min(MAX_CHUNK_BYTES, number(doc, "totalBytes") - received)) throw new IllegalArgumentException("分片长度错误");
        files.put(key, new ByteArrayInputStream(bytes), bytes.length, "application/octet-stream");
        doc.put("receivedBytes", received + bytes.length);
        documents.save(COLLECTION, id, doc);
        return view(doc);
    }

    /** 不消费暂存文件；发布失败后可修正元数据重试，成功后再显式完成。 */
    public synchronized byte[] read(Long owner, String id) {
        var doc = owned(owner, id);
        long total = number(doc, "totalBytes");
        if (number(doc, "receivedBytes") != total) throw new IllegalArgumentException("上传尚未完成");
        try {
            var output = new ByteArrayOutputStream(Math.toIntExact(total));
            for (long offset = 0; offset < total; offset += MAX_CHUNK_BYTES) {
                try (var input = files.get(key(id, offset)).inputStream()) {
                    byte[] bytes = input.readNBytes((int) Math.min(MAX_CHUNK_BYTES, total - offset) + 1);
                    if (bytes.length != Math.min(MAX_CHUNK_BYTES, total - offset)) throw new IllegalArgumentException("分片损坏");
                    output.write(bytes);
                }
            }
            byte[] bytes = output.toByteArray();
            if (!hash(bytes).equals(doc.get("sha256"))) throw new IllegalArgumentException("上传文件 SHA-256 校验失败");
            return bytes;
        } catch (IOException e) { throw new IllegalStateException("读取暂存文件失败", e); }
    }

    public synchronized Map<String, Object> abort(Long owner, String id) {
        remove(owned(owner, id));
        return Map.of("removed", true);
    }

    private Map<String, Object> owned(Long owner, String id) {
        if (owner == null || id == null || !id.matches("[a-f0-9-]{36}")) throw new IllegalArgumentException("上传不存在");
        var doc = documents.findById(COLLECTION, id).orElseThrow(() -> new IllegalArgumentException("上传不存在"));
        if (!String.valueOf(owner).equals(doc.get("ownerId"))) throw new IllegalArgumentException("上传不存在");
        if (number(doc, "expiresAt") <= clock.millis()) { remove(doc); throw new IllegalArgumentException("上传已过期"); }
        return doc;
    }

    private void remove(Map<String, Object> doc) {
        String id = String.valueOf(doc.get("uploadId"));
        // 删除全部可能的分片，也清理写入分片后、记录进度前异常留下的最后一片。
        for (long offset = 0; offset < Math.min(number(doc, "totalBytes"), number(doc, "receivedBytes") + MAX_CHUNK_BYTES); offset += MAX_CHUNK_BYTES) {
            files.delete(key(id, offset));
        }
        documents.delete(COLLECTION, id);
    }

    private static Map<String, Object> view(Map<String, Object> doc) {
        Map<String, Object> result = new LinkedHashMap<>(doc);
        result.remove("ownerId");
        result.put("chunkBytes", MAX_CHUNK_BYTES);
        result.put("complete", number(doc, "receivedBytes") == number(doc, "totalBytes"));
        return result;
    }

    private static long number(Map<String, Object> doc, String key) { return Long.parseLong(String.valueOf(doc.get(key))); }
    private static String key(String id, long offset) { return "release-uploads/" + id + "/" + offset; }
    public static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}

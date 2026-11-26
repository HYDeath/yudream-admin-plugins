package online.yudream.base.plugin.ymcl.interfaces.support;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;
import online.yudream.base.plugin.ymcl.application.service.YmclPdsMirrorService;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MIP 分批对象上传通道（GET / POST /mip/api/packs/{packId}/ingest/objects）。
 *
 * 启动器发布整合包时先把文件按 8 MiB 分块经本通道灌入 CAS，再走
 * ingest/delta 只声明 sha512，避免把整包塞进单个 multipart 请求。
 *
 * 协议要点（与启动器 upload.rs 逐字对齐）：
 * - GET 返回 {"chunkBytes": 8388608}，启动器探查后必须与之相等，否则判定
 *   协议不兼容；404/405 会被启动器解读为「适配器太旧」并中止发布。
 * - POST 的文本 part objects 是 JSON 数组 [{sha512,size,chunk}]，二进制
 *   part file0..fileN 与本批条目同序；chunk 是文件内块序号（0 起），size
 *   是整文件字节数，末块长度取余。
 * - 分块先落临时键，凑齐一个文件的全部块后按序拼接、流式重算 sha512，
 *   与声明值一致才写入 cas/{sha512}；CAS 命中时跳过写入但仍计入 accepted，
 *   天然去重。
 *
 * 临时键只按 sha512 分目录、不掺 packId：CAS 本身是全局内容寻址，同内容
 * 的两个发布者共享同一批临时块不会互相污染（拼接结果由摘要复核兜底）。
 */
public final class YmclMipObjectUploads {

    /** 与启动器 CHUNK_BYTES 一致：8 MiB。 */
    public static final long CHUNK_BYTES = 8L * 1024 * 1024;

    private static final String CAS_PREFIX = "cas/";
    private static final String TEMP_PREFIX = "tmp/mip-objects/";
    private static final String PART_PREFIX = "file";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final PluginFileStore files;

    public YmclMipObjectUploads(PluginFileStore files) {
        this.files = files;
    }

    /** GET：返回启动器探测的分块大小。 */
    public PluginHttpResponse limits() {
        Map<String, Object> payload = new LinkedHashMap<>();
        // 宿主全局把 Long 序列化成字符串（JacksonConfig 的 ToStringSerializer），
        // 而启动器用 as_u64() 比对，字符串会判定协议不兼容；8 MiB 在 int 范围内，按 int 下发。
        payload.put("chunkBytes", (int) CHUNK_BYTES);
        return PluginHttpResponse.rawJson(200, payload);
    }

    /** POST：接收一批分块，逐条校验长度与摘要后写入 CAS。 */
    public PluginHttpResponse accept(PluginHttpRequest request) {
        PluginHttpPart objectsPart = request.parts().get("objects");
        if (objectsPart == null || objectsPart.data().length == 0) {
            return error(400, "invalid_body", "multipart part 'objects' is required");
        }
        List<Map<String, Object>> entries;
        try {
            entries = JSON.readValue(objectsPart.text(),
                    new TypeReference<List<Map<String, Object>>>() {
                    });
        } catch (Exception parseError) {
            return error(400, "invalid_body", "part 'objects' must be a JSON array");
        }
        if (entries == null || entries.isEmpty()) {
            return error(400, "invalid_body", "part 'objects' must not be empty");
        }
        // 先整体校验再落盘：任何一条不合法都不能留下半个文件的临时块。
        List<Chunk> chunks = new ArrayList<>(entries.size());
        Map<String, Long> declaredSizes = new LinkedHashMap<>();
        for (int index = 0; index < entries.size(); index++) {
            Map<String, Object> entry = entries.get(index);
            String sha512 = YmclPdsMirrorService.hash(text(entry.get("sha512")));
            if (sha512 == null) {
                return error(400, "invalid_sha512", "entry " + index + " has an invalid sha512");
            }
            Long size = number(entry.get("size"));
            if (size == null || size < 0) {
                return error(400, "invalid_body", "entry " + index + " has an invalid size");
            }
            Long chunkIndex = number(entry.get("chunk"));
            if (chunkIndex == null || chunkIndex < 0) {
                return error(400, "invalid_body", "entry " + index + " has an invalid chunk");
            }
            Long known = declaredSizes.putIfAbsent(sha512, size);
            if (known != null && !known.equals(size)) {
                return error(400, "size_mismatch",
                        "object " + sha512 + " declared with conflicting sizes");
            }
            long expected = expectedLength(size, chunkIndex);
            if (expected < 0) {
                return error(400, "size_mismatch",
                        "chunk " + chunkIndex + " is out of range for size " + size);
            }
            PluginHttpPart part = request.parts().get(PART_PREFIX + index);
            if (part == null) {
                return error(400, "invalid_body", "missing binary part " + PART_PREFIX + index);
            }
            if (part.data().length != expected) {
                return error(400, "size_mismatch", "chunk " + index + " expected " + expected
                        + " bytes but received " + part.data().length);
            }
            chunks.add(new Chunk(sha512, size, chunkIndex, part.data()));
        }
        for (Chunk chunk : chunks) {
            // 整对象已在 CAS：分块无需落盘，但本批仍计为已接收（客户端要求
            // accepted 等于批大小）。已存长度与声明不符说明是坏请求。
            Long stored = storedLength(CAS_PREFIX + chunk.sha512);
            if (stored != null) {
                if (!stored.equals(chunk.size)) {
                    return error(400, "size_mismatch", "object " + chunk.sha512 + " exists with "
                            + stored + " bytes but " + chunk.size + " was declared");
                }
                continue;
            }
            files.put(tempKey(chunk.sha512, chunk.chunkIndex),
                    new ByteArrayInputStream(chunk.bytes), chunk.bytes.length,
                    "application/octet-stream");
        }
        // 同一 sha512 可能在同一批里带多块，逐对象判断是否已凑齐再拼接。
        for (Map.Entry<String, Long> object : declaredSizes.entrySet()) {
            if (storedLength(CAS_PREFIX + object.getKey()) != null) {
                continue;
            }
            PluginHttpResponse failure = assemble(object.getKey(), object.getValue());
            if (failure != null) {
                return failure;
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("accepted", entries.size());
        return PluginHttpResponse.rawJson(200, payload);
    }

    /**
     * 凑齐全部块的对象按序拼接：第一遍流式算 sha512，与声明不符即拒绝并
     * 清掉临时块；一致则第二遍写入 cas/{sha512}。返回 null 表示该对象
     * 尚未集齐（留给后续批次）或已成功入库。
     */
    private PluginHttpResponse assemble(String sha512, long size) {
        List<String> keys = chunkKeys(sha512, size);
        for (String key : keys) {
            if (getOrNull(key) == null) {
                return null;
            }
        }
        String actual = digest(keys);
        if (!sha512.equals(actual)) {
            for (String key : keys) {
                deleteQuietly(key);
            }
            return error(400, "hash_mismatch",
                    "object " + sha512 + " hashes to " + actual);
        }
        if (storedLength(CAS_PREFIX + sha512) == null) {
            try (InputStream input = new ChunkSequence(keys, files)) {
                files.put(CAS_PREFIX + sha512, input, size, "application/octet-stream");
            } catch (IOException writeError) {
                return error(500, "object_write_failed", "object cannot be stored");
            }
        }
        for (String key : keys) {
            deleteQuietly(key);
        }
        return null;
    }

    private String digest(List<String> keys) {
        try (InputStream input = new ChunkSequence(keys, files)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            byte[] buffer = new byte[256 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            StringBuilder hex = new StringBuilder(128);
            for (byte item : digest.digest()) {
                hex.append(String.format("%02x", item));
            }
            return hex.toString();
        } catch (IOException | java.security.NoSuchAlgorithmException readError) {
            throw new IllegalStateException(readError);
        }
    }

    private static List<String> chunkKeys(String sha512, long size) {
        List<String> keys = new ArrayList<>();
        for (long index = 0; index < chunkCount(size); index++) {
            keys.add(tempKey(sha512, index));
        }
        return keys;
    }

    private static long chunkCount(long size) {
        return size == 0 ? 1 : (size + CHUNK_BYTES - 1) / CHUNK_BYTES;
    }

    /** 第 chunk 块应有的字节数；块序号越界返回 -1。 */
    private static long expectedLength(long size, long chunk) {
        if (chunk >= chunkCount(size)) {
            return -1;
        }
        long offset = chunk * CHUNK_BYTES;
        return Math.min(CHUNK_BYTES, size - offset);
    }

    private static String tempKey(String sha512, long chunk) {
        return TEMP_PREFIX + sha512 + "/" + chunk;
    }

    private Long storedLength(String objectKey) {
        PluginStoredFile stored = getOrNull(objectKey);
        return stored == null ? null : stored.contentLength();
    }

    private PluginStoredFile getOrNull(String objectKey) {
        try {
            return files.get(objectKey);
        } catch (RuntimeException miss) {
            return null;
        }
    }

    private void deleteQuietly(String objectKey) {
        try {
            files.delete(objectKey);
        } catch (RuntimeException ignored) {
            // 清临时块失败不影响已入库对象，残留块下次上传会覆盖。
        }
    }

    private static String text(Object value) {
        return value instanceof String string ? string : null;
    }

    private static Long number(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String string) {
            try {
                return Long.parseLong(string.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private record Chunk(String sha512, long size, long chunkIndex, byte[] bytes) {
    }

    /** 按序惰性打开各临时块，避免把整个文件读进内存。 */
    private static final class ChunkSequence extends InputStream {
        private final List<String> keys;
        private final PluginFileStore files;
        private int index;
        private InputStream current = InputStream.nullInputStream();

        private ChunkSequence(List<String> keys, PluginFileStore files) {
            this.keys = keys;
            this.files = files;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int read = read(one, 0, 1);
            return read == -1 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            while (true) {
                int read = current.read(buffer, offset, length);
                if (read != -1) {
                    return read;
                }
                if (index >= keys.size()) {
                    return -1;
                }
                current.close();
                current = files.get(keys.get(index++)).inputStream();
            }
        }

        @Override
        public void close() throws IOException {
            current.close();
        }
    }

    private static PluginHttpResponse error(int status, String code, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", code);
        payload.put("message", message);
        return PluginHttpResponse.rawJson(status, payload);
    }
}

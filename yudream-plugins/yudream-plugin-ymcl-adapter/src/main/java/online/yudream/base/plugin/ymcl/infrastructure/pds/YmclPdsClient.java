package online.yudream.base.plugin.ymcl.infrastructure.pds;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.ymcl.domain.storage.YmclRemoteObjectStore;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** 企业 PDS API：Key 直接使用 Bearer，上传数据请求不携带 Key。 */
public final class YmclPdsClient implements YmclRemoteObjectStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final int PART_BYTES = 16 * 1024 * 1024;
    private final YmclPdsConfig config;
    private final HttpClient http;
    private final URI endpoint;
    private final Predicate<URI> signedUrlPolicy;
    private final String userAgent;
    private String folderId;
    private final Map<String, String> categoryFolders = new java.util.LinkedHashMap<>();

    public YmclPdsClient(YmclPdsConfig config) {
        this(config, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                        .followRedirects(HttpClient.Redirect.NEVER).build(),
                URI.create("https://" + config.domainId() + ".api.aliyunfile.com"), YmclPdsClient::isSignedUrl);
    }

    // 包内测试可提供本地 HTTP 服务；生产构造器固定 HTTPS 企业 endpoint。
    YmclPdsClient(YmclPdsConfig config, HttpClient http, URI endpoint, Predicate<URI> signedUrlPolicy) {
        this(config, http, endpoint, signedUrlPolicy, "YuDream-YMCL-PDS/1.0");
    }

    YmclPdsClient(YmclPdsConfig config, HttpClient http, URI endpoint, Predicate<URI> signedUrlPolicy, String userAgent) {
        this.config = config;
        this.http = http;
        this.endpoint = endpoint;
        this.signedUrlPolicy = signedUrlPolicy;
        this.userAgent = userAgent;
    }

    private static boolean isSignedUrl(URI uri) {
        String host = uri.getHost();
        return "https".equals(uri.getScheme()) && host != null && uri.getUserInfo() == null
                && (uri.getPort() == -1 || uri.getPort() == 443)
                && (host.endsWith(".aliyunfile.com") || host.endsWith(".aliyunpds.com")
                    || host.endsWith(".aliyuncs.com"));
    }

    private synchronized String folder() throws IOException, InterruptedException {
        if (folderId == null) {
            Map<String, Object> result = api("/v2/file/create", Map.of("drive_id", config.driveId(),
                    "parent_file_id", config.parentFileId(), "name", config.folderName(),
                    "type", "folder", "check_name_mode", "refuse"));
            folderId = required(result, "file_id");
            if (result.containsKey("type") && !"folder".equals(result.get("type"))) {
                folderId = null;
                throw new IOException("PDS.FolderNameConflict");
            }
        }
        return folderId;
    }

    @Override
    public StoredObject upload(Path file, String sha512, String sha1, long size)
            throws IOException, InterruptedException {
        return upload(file, sha512, sha1, size, "");
    }

    private synchronized String categoryFolder(String path) throws IOException, InterruptedException {
        String parent = folder();
        if (path == null || path.isBlank()) return parent;
        if (!path.matches("[a-zA-Z0-9_-]{1,64}(/[a-zA-Z0-9_-]{1,64}){0,5}")) {
            throw new IOException("PDS.InvalidCategoryPath");
        }
        String key = "";
        for (String segment : path.split("/")) {
            key += "/" + segment;
            String known = categoryFolders.get(key);
            if (known == null) {
                Map<String, Object> result = api("/v2/file/create", Map.of("drive_id", config.driveId(),
                        "parent_file_id", parent, "name", segment, "type", "folder", "check_name_mode", "refuse"));
                if (result.containsKey("type") && !"folder".equals(result.get("type"))) {
                    throw new IOException("PDS.FolderNameConflict");
                }
                known = required(result, "file_id");
                if (categoryFolders.size() >= 512) categoryFolders.remove(categoryFolders.keySet().iterator().next());
                categoryFolders.put(key, known);
            }
            parent = known;
        }
        return parent;
    }

    @Override
    public StoredObject upload(Path file, String sha512, String sha1, long size, String categoryPath)
            throws IOException, InterruptedException {
        if (size < 0 || size > config.maxObjectBytes() || Files.size(file) != size) {
            throw new IOException("PDS.InvalidSize");
        }
        int count = Math.max(1, (int) ((size + PART_BYTES - 1) / PART_BYTES));
        List<Map<String, Object>> parts = new ArrayList<>();
        for (int n = 1; n <= count; n++) parts.add(Map.of("part_number", n));
        Map<String, Object> created = api("/v2/file/create", Map.of(
                "drive_id", config.driveId(), "parent_file_id", categoryFolder(categoryPath), "name", sha512,
                "type", "file", "size", size, "content_hash_name", "sha1", "content_hash", sha1,
                "check_name_mode", "refuse", "part_info_list", parts));
        String fileId = required(created, "file_id");
        if (Boolean.TRUE.equals(created.get("exist")) && !Boolean.TRUE.equals(created.get("rapid_upload"))) {
            Map<String, Object> existing = api("/v2/file/get", Map.of("drive_id", config.driveId(), "file_id", fileId));
            if ("available".equals(existing.get("status"))) return verify(existing, fileId, size, sha1);
            // 未完成的同名对象不能当作可下载对象，也不能覆盖其它内容。
            if (!created.containsKey("upload_id")) throw new IOException("PDS.ObjectIncomplete");
        }
        if (!Boolean.TRUE.equals(created.get("rapid_upload"))) {
            List<?> urls = created.get("part_info_list") instanceof List<?> list ? list : List.of();
            if (urls.size() != count) throw new IOException("PDS.InvalidUploadParts");
            try (InputStream input = Files.newInputStream(file)) {
                for (int n = 0; n < count; n++) {
                    if (!(urls.get(n) instanceof Map<?, ?> part)
                            || !(part.get("part_number") instanceof Number number) || number.intValue() != n + 1) {
                        throw new IOException("PDS.InvalidUploadParts");
                    }
                    byte[] bytes = input.readNBytes((int) Math.min(PART_BYTES, size - (long) n * PART_BYTES));
                    URI url = checkedUri(String.valueOf(part.get("upload_url")));
                    HttpRequest request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(3))
                            .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
                    HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
                    if (response.statusCode() / 100 != 2) throw new IOException("PDS.UploadHTTP" + response.statusCode());
                }
            }
            api("/v2/file/complete", Map.of("drive_id", config.driveId(), "file_id", fileId,
                    "upload_id", required(created, "upload_id")));
        }
        Map<String, Object> stored = api("/v2/file/get", Map.of("drive_id", config.driveId(), "file_id", fileId));
        return verify(stored, fileId, size, sha1);
    }

    private StoredObject verify(Map<String, Object> stored, String fileId, long size, String sha1) throws IOException {
        if (!"file".equals(stored.get("type")) || !"available".equals(stored.get("status"))
                || !(stored.get("size") instanceof Number length) || length.longValue() != size
                || !sha1.equalsIgnoreCase(String.valueOf(stored.get("content_hash")))) {
            throw new IOException("PDS.RemoteIntegrityMismatch");
        }
        return new StoredObject(fileId, size, sha1);
    }

    @Override
    public DownloadLink downloadLink(String fileId) throws IOException, InterruptedException {
        Instant requestedAt = Instant.now();
        Map<String, Object> result = api("/v2/file/get_download_url", Map.of("drive_id", config.driveId(),
                "file_id", fileId, "expire_sec", 900));
        String url = checkedUri(required(result, "url")).toString();
        Instant expiry = requestedAt.plusSeconds(900);
        if (result.get("expiration") instanceof String value) {
            try {
                Instant parsed = Instant.parse(value);
                if (parsed.isBefore(expiry)) expiry = parsed;
            } catch (java.time.format.DateTimeParseException ignored) {
                throw new IOException("PDS.InvalidExpiration");
            }
        }
        if (!expiry.isAfter(Instant.now().plusSeconds(30))) throw new IOException("PDS.ExpiredDownloadLink");
        return new DownloadLink(url, expiry);
    }

    private URI checkedUri(String url) throws IOException {
        try {
            URI uri = URI.create(url);
            if (signedUrlPolicy.test(uri)) return uri;
        } catch (IllegalArgumentException ignored) { /* 不回传含签名的错误 URL */ }
        throw new IOException("PDS.InvalidSignedUrl");
    }

    private Map<String, Object> api(String path, Map<String, Object> body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve(path)).timeout(Duration.ofSeconds(45))
                .header("Authorization", "Bearer " + config.apiKey()).header("Content-Type", "application/json")
                .header("User-Agent", userAgent)
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))).build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream input = response.body()) {
            byte[] bytes = input.readNBytes(1024 * 1024 + 1);
            if (bytes.length > 1024 * 1024) throw new IOException("PDS.ResponseTooLarge");
            if (response.statusCode() / 100 != 2) {
                String code = "HTTP" + response.statusCode();
                try {
                    Object upstream = JSON.readValue(bytes, MAP).get("code");
                    if (upstream instanceof String s && s.matches("[A-Za-z0-9_.-]{1,128}")) code = s;
                } catch (IOException ignored) { /* 错误正文可能含签名或凭据，不外传 */ }
                throw new IOException("PDS." + code);
            }
            try { return JSON.readValue(bytes, MAP); }
            catch (IOException e) { throw new IOException("PDS.InvalidResponse"); }
        }
    }

    private static String required(Map<String, Object> value, String key) throws IOException {
        if (value.get(key) instanceof String s && !s.isBlank()) return s;
        throw new IOException("PDS.MissingField." + key);
    }

    @Override
    public void close() { http.shutdownNow(); }
}

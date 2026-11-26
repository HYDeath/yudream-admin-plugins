package online.yudream.base.plugin.ymcl.infrastructure.pds;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.ymcl.domain.resource.YmclResourceCatalog;
import online.yudream.base.plugin.ymcl.domain.resource.YmclResourceMetadata;
import online.yudream.base.plugin.ymcl.domain.resource.YmclResourceRequest;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 官方 API 固定 origin；仅 CF 元数据请求携带 CF Key，不接收客户端认证头。 */
public final class YmclResourceCatalogClient implements YmclResourceCatalog {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> MR_HOSTS = Set.of("cdn.modrinth.com", "cdn-alt.modrinth.com");
    private static final Set<String> CF_HOSTS = Set.of("edge.forgecdn.net", "mediafilez.forgecdn.net", "media.forgecdn.net");
    private final HttpClient http;
    private final URI modrinth;
    private final URI curseforge;
    private final String cfKey;

    public YmclResourceCatalogClient(YmclResourceProxyConfig config) {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build(),
                URI.create("https://api.modrinth.com"), URI.create("https://api.curseforge.com"), config.curseforgeApiKey());
    }

    YmclResourceCatalogClient(HttpClient http, URI modrinth, URI curseforge, String cfKey) {
        this.http = http;
        this.modrinth = modrinth;
        this.curseforge = curseforge;
        this.cfKey = cfKey;
    }

    @Override
    public YmclResourceMetadata resolve(YmclResourceRequest request) throws IOException, InterruptedException {
        try { return request.provider().equals("modrinth") ? modrinth(request) : curseforge(request); }
        catch (IllegalArgumentException e) { throw new IOException("resource_invalid_metadata"); }
    }

    private YmclResourceMetadata modrinth(YmclResourceRequest request) throws IOException, InterruptedException {
        JsonNode version = api(false, "/v2/project/" + request.projectId() + "/version/" + request.versionId(), null);
        if ((!request.versionId().equals(text(version, "id")) && !request.versionId().equals(text(version, "version_number")))
                || !request.projectId().equals(text(version, "project_id"))) {
            throw new IOException("resource_identity_mismatch");
        }
        JsonNode file = null;
        for (JsonNode candidate : version.path("files")) {
            if (request.filename().equals(text(candidate, "filename")) && matchesSource(request, text(candidate, "url"))) {
                file = candidate;
                break;
            }
        }
        if (file == null) throw new IOException("resource_file_not_found");
        JsonNode project = api(false, "/v2/project/" + request.projectId(), null);
        if (!request.projectId().equals(text(project, "id"))) throw new IOException("resource_identity_mismatch");
        String type = text(project, "project_type");
        var loaders = strings(version.path("loaders"));
        if (loaders.contains("datapack")) type = "datapack";
        if (!Set.of("mod", "modpack", "resourcepack", "shader", "datapack").contains(type)) type = "other";
        LinkedHashSet<String> categories = new LinkedHashSet<>(strings(project.path("categories")));
        categories.addAll(strings(project.path("additional_categories")));
        String sha512 = hash(file.path("hashes"), "sha512", 128);
        if (sha512 == null) throw new IOException("resource_hash_missing");
        return new YmclResourceMetadata("modrinth", request.projectId(), text(version, "id"), request.filename(),
                title(project, "title"), type, List.copyOf(categories), strings(version.path("game_versions")), loaders,
                sha512, hash(file.path("hashes"), "sha1", 40), file.path("size").asLong(-1), List.of(text(file, "url")));
    }

    private YmclResourceMetadata curseforge(YmclResourceRequest request) throws IOException, InterruptedException {
        if (cfKey.isBlank()) throw new IOException("resource_curseforge_key_missing");
        JsonNode files = api(true, "/v1/mods/files", JSON.writeValueAsBytes(
                java.util.Map.of("fileIds", List.of(Long.parseLong(request.versionId()))))).path("data");
        JsonNode file = null;
        for (JsonNode candidate : files) {
            if (request.versionId().equals(candidate.path("id").asText())) { file = candidate; break; }
        }
        if (file == null || !request.filename().equals(text(file, "fileName"))
                || file.path("gameId").asInt() != 432) throw new IOException("resource_file_not_found");
        String projectId = file.path("modId").asText();
        if (!projectId.matches("[1-9][0-9]{0,15}")) throw new IOException("resource_invalid_metadata");
        JsonNode project = api(true, "/v1/mods/" + projectId, null).path("data");
        if (!projectId.equals(project.path("id").asText()) || project.path("gameId").asInt() != 432) {
            throw new IOException("resource_identity_mismatch");
        }
        if ((project.path("allowModDistribution").isBoolean() && !project.path("allowModDistribution").asBoolean())
                || !file.path("isAvailable").asBoolean(false) || !matchesSource(request, text(file, "downloadUrl"))) {
            throw new IOException("resource_distribution_disabled");
        }
        String sha1 = null;
        for (JsonNode hash : file.path("hashes")) {
            if (hash.path("algo").asInt() == 1) sha1 = hash(hash, "value", 40);
        }
        if (sha1 == null) throw new IOException("resource_hash_missing");
        String type = switch (project.path("classId").asInt()) {
            case 6 -> "mod";
            case 12 -> "resourcepack";
            case 4471 -> "modpack";
            case 6552 -> "shader";
            case 17 -> "world";
            case 6945 -> "datapack";
            default -> "other";
        };
        List<String> categories = new ArrayList<>();
        for (JsonNode category : project.path("categories")) {
            String slug = text(category, "slug");
            if (!slug.isBlank() && categories.size() < 128) categories.add(slug);
        }
        List<String> versions = strings(file.path("gameVersions"));
        List<String> loaders = versions.stream().map(value -> value.toLowerCase(Locale.ROOT))
                .filter(Set.of("forge", "fabric", "neoforge", "quilt", "liteloader")::contains).toList();
        // 已确认官方提供同一文件且允许分发，才使用 ForgeCDN 节点回退；部分 edge URL 会返回 404。
        var sources = new LinkedHashSet<>(List.of(request.sourceUrl(), text(file, "downloadUrl")));
        return new YmclResourceMetadata("curseforge", projectId, request.versionId(), request.filename(),
                title(project, "name"), type, categories, versions, loaders, null, sha1,
                file.path("fileLength").asLong(-1), List.copyOf(sources));
    }

    /** 必须是请求的同一个官方文件；拒绝元数据中的任意第三方 URL。 */
    static boolean matchesSource(YmclResourceRequest request, String value) {
        try {
            URI uri = URI.create(value);
            Set<String> hosts = request.provider().equals("modrinth") ? MR_HOSTS : CF_HOSTS;
            if (!"https".equals(uri.getScheme()) || !hosts.contains(uri.getHost()) || uri.getUserInfo() != null
                    || uri.getQuery() != null || uri.getFragment() != null || (uri.getPort() != -1 && uri.getPort() != 443)) return false;
            return request.id().equals(YmclResourceRequest.fromPluginPath("/v1/proxy" + uri.getRawPath()).id());
        } catch (IllegalArgumentException e) { return false; }
    }

    private JsonNode api(boolean cf, String path, byte[] body) throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder((cf ? curseforge : modrinth).resolve(path)).timeout(Duration.ofSeconds(25))
                .header("User-Agent", "yudream/ymcl-adapter-resource-proxy/0.15.0")
                .header("Accept", "application/json");
        if (cf) builder.header("x-api-key", cfKey);
        if (body == null) builder.GET();
        else builder.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body));
        var pending = http.sendAsync(builder.build(), info -> YmclSourceDownloader.limited(HttpResponse.BodySubscribers.ofByteArray(), 4 * 1024 * 1024));
        HttpResponse<byte[]> response;
        try { response = pending.get(30, TimeUnit.SECONDS); }
        catch (ExecutionException e) { throw new IOException("resource_api_read_failed"); }
        catch (TimeoutException e) { pending.cancel(true); throw new IOException("resource_api_timeout"); }
        catch (InterruptedException e) { pending.cancel(true); throw e; }
        if (response.statusCode() != 200) throw new IOException("resource_api_http_" + response.statusCode());
        try {
            JsonNode value = JSON.readTree(response.body());
            if (value == null || !value.isObject()) throw new IOException("resource_invalid_metadata");
            return value;
        }
        catch (IOException e) { throw new IOException("resource_invalid_metadata"); }
    }

    private static String text(JsonNode value, String key) { return value.path(key).asText(""); }
    private static String title(JsonNode value, String key) {
        String title = text(value, key);
        return title.substring(0, Math.min(title.length(), 512));
    }
    private static String hash(JsonNode value, String key, int length) {
        String hash = text(value, key).toLowerCase(Locale.ROOT);
        return hash.matches("[a-f0-9]{" + length + "}") ? hash : null;
    }
    private static List<String> strings(JsonNode values) {
        List<String> result = new ArrayList<>();
        if (values.isArray()) for (JsonNode value : values) {
            if (value.isTextual() && value.asText().length() <= 128 && result.size() < 128) result.add(value.asText());
        }
        return result;
    }

    @Override
    public void close() { http.shutdownNow(); }
}

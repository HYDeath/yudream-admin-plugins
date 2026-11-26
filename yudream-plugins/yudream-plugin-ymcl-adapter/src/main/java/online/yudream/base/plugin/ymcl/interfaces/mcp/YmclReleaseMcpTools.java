package online.yudream.base.plugin.ymcl.interfaces.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.ymcl.application.service.YmclReleaseUploads;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.interfaces.controller.YmclMipController;
import online.yudream.base.plugin.ymcl.interfaces.controller.YmclMipPacksController;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** 发布操作复用网页用例与数据范围；MCP 只负责结构化参数、身份和分片传输。 */
public final class YmclReleaseMcpTools {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final YmclMipPacksController packs;
    private final YmclMipController servers;
    private final YmclReleaseUploads uploads;
    private final Supplier<String> origin;
    private record Invocation(PluginAiExecutionContext context, Map<String, Object> args) {}

    public YmclReleaseMcpTools(YmclMipPacksController packs, YmclMipController servers,
            YmclReleaseUploads uploads, Supplier<String> origin) {
        this.packs = packs;
        this.servers = servers;
        this.uploads = uploads;
        this.origin = origin;
    }

    public List<PluginAiTool> tools() {
        List<PluginAiTool> result = new ArrayList<>();
        result.add(tool("ymcl_pack_list", "查询客户端包", false, pageSchema(), i ->
                paged(response(packs.listPacks(request(i, "GET", "/v1/admin/packs", Map.of(), Map.of()))), "packs", i.args())));
        result.add(tool("ymcl_pack_versions", "查询客户端版本", false, schema(Map.of("packId", id(), "channel", text(), "page", integer(1, 100000), "size", integer(1, 200)), "packId"), i ->
                paged(response(packs.adminVersions(request(i, "GET", packPath(i) + "/versions", Map.of(), Map.of()))), "versions", i.args())));
        result.add(tool("ymcl_pack_manifest", "查询客户端文件清单", false,
                schema(Map.of("packId", id(), "version", id(), "page", integer(1, 100000), "size", integer(1, 200)), "packId", "version"), i ->
                paged(response(packs.adminManifest(request(i, "GET", packPath(i) + "/manifest/" + identifier(i.args(), "version"), Map.of(), Map.of()))), "files", i.args())));
        result.add(tool("ymcl_pack_metadata_save", "编辑客户端包说明", true,
                schema(Map.of("packId", id(), "body", schema(Map.of("name", text(), "description", text(), "icon", text(), "defaultChannel", text()))), "packId", "body"), i ->
                response(packs.updatePack(request(i, "PUT", "/v1/admin/packs/" + identifier(i.args(), "packId"), map(i.args().get("body")), Map.of())))));
        result.add(tool("ymcl_server_list", "查询发包服务器", false, pageSchema(), i ->
                response(servers.adminServers(request(i, "GET", "/v1/admin/servers", Map.of(), Map.of())))));
        result.add(tool("ymcl_server_binding_save", "绑定服务器客户端", true,
                schema(Map.of("serverId", id(), "body", schema(Map.of("packId", text(), "mcVersion", text(), "channel", text(),
                        "pinnedVersion", nullableText(), "optionalPackId", text(), "optionalChannel", text(), "optionalPinnedVersion", nullableText(), "updatePolicy", policy()))), "serverId", "body"), i ->
                response(servers.putBinding(request(i, "PUT", "/mip/api/servers/" + identifier(i.args(), "serverId") + "/binding", map(i.args().get("body")), Map.of())))));
        result.add(tool("ymcl_pack_version_yank", "撤回客户端版本", true,
                schema(Map.of("packId", id(), "version", id()), "packId", "version"), i ->
                response(packs.yankVersion(request(i, "POST", packPath(i) + "/versions/" + identifier(i.args(), "version") + "/yank", Map.of(), Map.of())))));
        result.add(tool("ymcl_upload_begin", "开始客户端文件上传", true,
                schema(Map.of("filename", text(), "totalBytes", integer(1, YmclReleaseUploads.MAX_FILE_BYTES), "sha256", Map.of("type", "string", "pattern", "^[0-9a-f]{64}$")), "filename", "totalBytes", "sha256"), i ->
                uploads.begin(i.context().userId(), string(i.args(), "filename"), number(i.args(), "totalBytes", 0), string(i.args(), "sha256"))));
        result.add(tool("ymcl_upload_chunk", "上传客户端文件分片", true,
                schema(Map.of("uploadId", id(), "offset", integer(0, YmclReleaseUploads.MAX_FILE_BYTES), "contentBase64", Map.of("type", "string", "maxLength", 4 * ((YmclReleaseUploads.MAX_CHUNK_BYTES + 2) / 3))), "uploadId", "offset", "contentBase64"), i -> {
                    String encoded = string(i.args(), "contentBase64");
                    if (encoded.length() > 4 * ((YmclReleaseUploads.MAX_CHUNK_BYTES + 2) / 3)) throw new IllegalArgumentException("分片超过传输上限");
                    return uploads.chunk(i.context().userId(), identifier(i.args(), "uploadId"), number(i.args(), "offset", -1), Base64.getDecoder().decode(encoded));
                }));
        result.add(tool("ymcl_upload_status", "查询客户端上传进度", false, schema(Map.of("uploadId", id()), "uploadId"), i ->
                uploads.status(i.context().userId(), identifier(i.args(), "uploadId"))));
        result.add(tool("ymcl_upload_abort", "取消客户端暂存上传", true, schema(Map.of("uploadId", id()), "uploadId"), i ->
                uploads.abort(i.context().userId(), identifier(i.args(), "uploadId"))));
        result.add(tool("ymcl_pack_publish", "发布完整 mrpack 客户端", true,
                schema(Map.of("packId", id(), "version", id(), "uploadId", id(), "channel", text(), "notes", text(), "testOnly", Map.of("type", "boolean"), "bind", bindSchema()), "packId", "version", "uploadId"), this::publish));
        result.add(tool("ymcl_pack_delta_publish", "发布客户端增量更新", true,
                schema(Map.of("packId", id(), "delta", Map.of("type", "object", "required", List.of("version", "baseVersion")),
                        "uploadIds", Map.of("type", "array", "items", id(), "maxItems", 512)), "packId", "delta", "uploadIds"), this::delta));
        result.add(downloadTool());
        return List.copyOf(result);
    }

    private Map<String, Object> publish(Invocation i) {
        String uploadId = identifier(i.args(), "uploadId");
        byte[] archive = uploads.read(i.context().userId(), uploadId);
        Map<String, PluginHttpPart> parts = new LinkedHashMap<>();
        parts.put("file", new PluginHttpPart("file", "client.mrpack", "application/x-modrinth-modpack+zip", archive));
        for (String key : List.of("version", "channel", "notes", "testOnly", "bind")) {
            if (i.args().get(key) != null) parts.put(key, part(key, i.args().get(key)));
        }
        Map<String, Object> report = response(packs.ingest(request(i, "POST", packPath(i) + "/ingest", Map.of(), parts)));
        cleanup(i, List.of(uploadId), report);
        report.remove("manifest");
        report.put("version", identifier(i.args(), "version"));
        return report;
    }

    private Map<String, Object> delta(Invocation i) {
        Map<String, Object> delta = map(i.args().get("delta"));
        identifier(delta, "version");
        identifier(delta, "baseVersion");
        if (!(i.args().get("uploadIds") instanceof List<?> ids) || ids.size() > 512) throw new IllegalArgumentException("需要 uploadIds 数组");
        int count = listSize(delta.get("changed")) + listSize(delta.get("added"));
        if (ids.size() != count) throw new IllegalArgumentException("uploadIds 须按 changed、added 顺序与文件一一对应");
        Map<String, PluginHttpPart> parts = new LinkedHashMap<>();
        parts.put("delta", part("delta", delta));
        long total = 0;
        for (int index = 0; index < ids.size(); index++) {
            if (!(ids.get(index) instanceof String id)) throw new IllegalArgumentException("uploadIds 必须为字符串");
            // 先核对大小再装载，整个增量发布与单包使用同一内存预算。
            total += number(uploads.status(i.context().userId(), id), "totalBytes", 0);
            if (total > YmclReleaseUploads.MAX_FILE_BYTES) throw new IllegalArgumentException("增量文件总量超过 256 MiB");
            byte[] bytes = uploads.read(i.context().userId(), id);
            String name = "file" + index;
            parts.put(name, new PluginHttpPart(name, name, "application/octet-stream", bytes));
        }
        Map<String, Object> report = response(packs.ingestDelta(request(i, "POST", packPath(i) + "/ingest/delta", Map.of(), parts)));
        cleanup(i, new java.util.LinkedHashSet<>(ids), report);
        report.remove("manifest");
        report.put("version", delta.get("version"));
        return report;
    }

    private void cleanup(Invocation i, Iterable<?> ids, Map<String, Object> report) {
        List<String> pending = new ArrayList<>();
        for (Object id : ids) {
            try { uploads.abort(i.context().userId(), (String) id); }
            catch (RuntimeException error) { pending.add((String) id); }
        }
        if (!pending.isEmpty()) report.put("cleanupPending", pending);
    }

    private PluginAiTool downloadTool() {
        return tool("ymcl_pack_download", "下载客户端包分片", false, YmclAdapterPlugin.VIEW_PERMISSION,
                schema(Map.of("packId", id(), "version", id(), "offset", integer(0, YmclReleaseUploads.MAX_FILE_BYTES),
                        "length", integer(1, YmclReleaseUploads.MAX_CHUNK_BYTES)), "packId", "version"), i -> {
                    var response = packs.packMrpack(request(i, "GET", packPath(i) + "/versions/" + identifier(i.args(), "version") + "/mrpack", Map.of(), Map.of()));
                    if (response.status() >= 400) return response(response);
                    byte[] bytes = (byte[]) response.body();
                    int offset = Math.toIntExact(number(i.args(), "offset", 0));
                    int length = Math.toIntExact(number(i.args(), "length", 98304));
                    if (offset < 0 || offset > bytes.length || length < 1 || length > YmclReleaseUploads.MAX_CHUNK_BYTES) throw new IllegalArgumentException("下载分片范围错误");
                    int end = Math.min(bytes.length, offset + length);
                    return Map.of("contentBase64", Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(bytes, offset, end)),
                            "offset", offset, "nextOffset", end, "totalBytes", bytes.length, "eof", end == bytes.length,
                            "sha256", YmclReleaseUploads.hash(bytes));
                });
    }

    private PluginAiTool tool(String name, String title, boolean write, Map<String, Object> schema, Function<Invocation, Map<String, Object>> execute) {
        return tool(name, title, write, YmclAdapterPlugin.PUBLISH_PERMISSION, schema, execute);
    }

    private PluginAiTool tool(String name, String title, boolean write, String permission,
            Map<String, Object> schema, Function<Invocation, Map<String, Object>> execute) {
        return new PluginAiTool() {
            public PluginAiToolDescriptor descriptor() {
                return new PluginAiToolDescriptor(name, title, title + "。上传使用 begin/chunk/status，摘要校验后 publish；增量 uploadIds 按 changed、added 顺序排列。版本不可覆盖，测试包需专门的查看和下载权限。",
                        permission, write ? PluginAiToolRisk.WRITE : PluginAiToolRisk.READ, false, Set.of("MCP"), schema);
            }
            public PluginAiToolResult execute(PluginAiExecutionContext context, PluginAiToolCall call) {
                if (context == null || context.userId() == null) throw new IllegalArgumentException("需要已认证的 MCP 用户");
                if (!context.hasPermission(permission) || !context.allowsTool(name) || write && !context.grantsWriteTool(name)) throw new IllegalArgumentException("没有操作权限：" + name);
                Map<String, Object> args = call.arguments();
                validate(args, schema, "arguments");
                Map<String, Object> result = new LinkedHashMap<>(execute.apply(new Invocation(context, args)));
                result.values().removeIf(java.util.Objects::isNull);
                return new PluginAiToolResult("ok", title, result);
            }
        };
    }

    private PluginHttpRequest request(Invocation i, String method, String path, Map<String, Object> body, Map<String, PluginHttpPart> parts) {
        try {
            String configured = origin.get();
            URI uri = URI.create(configured == null || configured.isBlank() ? "http://localhost" : configured);
            if (uri.getHost() == null || uri.getUserInfo() != null || !List.of("http", "https").contains(uri.getScheme())) throw new IllegalArgumentException("站点地址配置不正确");
            Map<String, List<String>> query = new LinkedHashMap<>();
            for (String key : List.of("page", "size", "channel")) if (i.args().get(key) != null) query.put(key, List.of(String.valueOf(i.args().get(key))));
            return new PluginHttpRequest(method, path, Map.of("Host", List.of(uri.getRawAuthority()), "X-Forwarded-Proto", List.of(uri.getScheme())), query,
                    JSON.writeValueAsString(body), parts, new PluginPrincipal(i.context().userId(), i.context().permissions()));
        } catch (java.io.IOException e) { throw new IllegalArgumentException("无法编码发布参数", e); }
    }

    private static PluginHttpPart part(String key, Object value) {
        try {
            String text = value instanceof Map<?, ?> ? JSON.writeValueAsString(value) : String.valueOf(value);
            if (text.length() > 1024 * 1024) throw new IllegalArgumentException("发布元数据过大");
            return new PluginHttpPart(key, null, "application/json", text.getBytes(StandardCharsets.UTF_8));
        } catch (java.io.IOException e) { throw new IllegalArgumentException("无法编码发布参数", e); }
    }

    private static Map<String, Object> response(PluginHttpResponse response) {
        if (response.status() >= 400) {
            Map<String, Object> error = map(response.body());
            throw new IllegalArgumentException("HTTP " + response.status() + " " + error.getOrDefault("message", error.getOrDefault("error", "操作失败")));
        }
        return new LinkedHashMap<>(map(response.body()));
    }

    private static Map<String, Object> paged(Map<String, Object> response, String key, Map<String, Object> args) {
        if (response.get(key) instanceof List<?> values) {
            int page = Math.toIntExact(number(args, "page", 1)), size = Math.toIntExact(number(args, "size", 100));
            if (page < 1 || size < 1 || size > 200) throw new IllegalArgumentException("分页参数错误");
            response.put(key, values.stream().skip((long) (page - 1) * size).limit(size).toList());
            response.put("total", values.size());
        }
        return response;
    }

    private static String packPath(Invocation i) { return "/mip/api/packs/" + identifier(i.args(), "packId"); }
    private static String identifier(Map<String, Object> args, String key) {
        String value = string(args, key);
        if (!value.matches("[a-zA-Z0-9][a-zA-Z0-9._+-]{0,127}")) throw new IllegalArgumentException("标识格式错误：" + key);
        return value;
    }
    private static String string(Map<String, Object> args, String key) {
        if (!(args.get(key) instanceof String value)) throw new IllegalArgumentException("需要字符串参数：" + key);
        return value;
    }
    private static long number(Map<String, Object> args, String key, long fallback) {
        Object value = args.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Number)) throw new IllegalArgumentException("需要数值参数：" + key);
        try { return new java.math.BigDecimal(value.toString()).longValueExact(); }
        catch (ArithmeticException e) { throw new IllegalArgumentException("需要整数参数：" + key); }
    }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?>)) throw new IllegalArgumentException("需要对象参数");
        return (Map<String, Object>) value;
    }
    private static int listSize(Object value) {
        if (value == null) return 0;
        if (!(value instanceof List<?> list)) throw new IllegalArgumentException("增量文件声明必须为数组");
        return list.size();
    }

    /** MCP 的执行入口也验证 schema，不能依赖调用端执行 JSON Schema。 */
    private static void validate(Object value, Map<?, ?> rule, String path) {
        Object type = rule.get("type");
        List<?> types = type instanceof List<?> list ? list : List.of(type);
        boolean valid = types.stream().anyMatch(t -> switch (String.valueOf(t)) {
            case "null" -> value == null;
            case "boolean" -> value instanceof Boolean;
            case "string" -> value instanceof String;
            case "object" -> value instanceof Map<?, ?>;
            case "array" -> value instanceof List<?>;
            case "integer" -> value instanceof Number number && new java.math.BigDecimal(number.toString()).stripTrailingZeros().scale() <= 0;
            default -> false;
        });
        if (!valid) throw new IllegalArgumentException("参数类型错误：" + path);
        if (rule.get("enum") instanceof List<?> choices && !choices.contains(value)) throw new IllegalArgumentException("参数取值错误：" + path);
        if (value instanceof String text) {
            if (rule.get("maxLength") instanceof Number max && text.length() > max.intValue()
                    || rule.get("pattern") instanceof String regex && !text.matches(regex)) throw new IllegalArgumentException("字符串参数错误：" + path);
        } else if (value instanceof Number number) {
            var n = new java.math.BigDecimal(number.toString());
            if (rule.get("minimum") instanceof Number min && n.compareTo(new java.math.BigDecimal(min.toString())) < 0
                    || rule.get("maximum") instanceof Number max && n.compareTo(new java.math.BigDecimal(max.toString())) > 0) throw new IllegalArgumentException("数值参数超限：" + path);
        } else if (value instanceof Map<?, ?> object) {
            if (rule.get("required") instanceof List<?> required) for (Object key : required) {
                if (!object.containsKey(key) || object.get(key) == null) throw new IllegalArgumentException("缺少参数：" + path + "." + key);
            }
            if (rule.get("properties") instanceof Map<?, ?> properties) for (var entry : object.entrySet()) {
                if (properties.get(entry.getKey()) instanceof Map<?, ?> nested) validate(entry.getValue(), nested, path + "." + entry.getKey());
                else if (Boolean.FALSE.equals(rule.get("additionalProperties"))) throw new IllegalArgumentException("未知参数：" + path + "." + entry.getKey());
            }
        } else if (value instanceof List<?> list) {
            if (rule.get("maxItems") instanceof Number max && list.size() > max.intValue()) throw new IllegalArgumentException("数组参数超限：" + path);
            if (rule.get("items") instanceof Map<?, ?> item) for (Object entry : list) validate(entry, item, path + "[]");
        }
    }
    private static Map<String, Object> text() { return Map.of("type", "string", "maxLength", 20000); }
    private static Map<String, Object> nullableText() { return Map.of("type", List.of("string", "null")); }
    private static Map<String, Object> id() { return Map.of("type", "string", "pattern", "^[a-zA-Z0-9][a-zA-Z0-9._+-]{0,127}$"); }
    private static Map<String, Object> integer(long min, long max) { return Map.of("type", "integer", "minimum", min, "maximum", max); }
    private static Map<String, Object> policy() { return Map.of("type", "string", "enum", List.of("prompt", "background", "launch-only")); }
    private static Map<String, Object> bindSchema() { return schema(Map.of("serverId", id(), "updatePolicy", policy(), "optional", Map.of("type", "boolean")), "serverId"); }
    private static Map<String, Object> pageSchema() { return schema(Map.of("page", integer(1, 100000), "size", integer(1, 200))); }
    private static Map<String, Object> schema(Map<String, Object> properties, String... required) {
        return Map.of("type", "object", "properties", properties, "required", List.of(required), "additionalProperties", false);
    }
}

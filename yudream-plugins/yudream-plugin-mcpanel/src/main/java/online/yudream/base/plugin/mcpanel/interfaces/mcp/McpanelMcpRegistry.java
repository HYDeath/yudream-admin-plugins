package online.yudream.base.plugin.mcpanel.interfaces.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import online.yudream.base.plugin.mcpanel.domain.McpanelBusinessException;
import online.yudream.base.plugin.mcpanel.infrastructure.support.McpanelJson;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.http.PluginSseStream;
import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;
import java.util.regex.Pattern;

/**
 * MCP 边界适配器。仅绑定本插件明确登记的控制器操作，不接收 URL、HTTP 方法、
 * principal 或权限。权限直接取端点注解，身份只取宿主执行上下文；执行仍经过原边界守卫。
 * mcp-operations.json 是操作名称、参数与风险清单，覆盖测试禁止端点静默遗漏。
 */
public final class McpanelMcpRegistry {
    static final int MAX_TRANSFER_BYTES = 8 * 1024 * 1024;
    private static final Pattern PARAMETER = Pattern.compile("\\{([^}]+)}");
    private static final Set<String> TRIGGERS = Set.of("MENTION", "MCP");
    static final String BOOTSTRAP = "McpanelAdminController.bootstrap";
    private static final Map<String, Operation> OPERATIONS = loadOperations();

    record Operation(String name, String title, String module, boolean readOnly, boolean stream, boolean binary,
                     Map<String, Object> query, Map<String, Object> body, String uploadPart,
                     String captureMethod) { }

    private McpanelMcpRegistry() { }

    static String moduleOf(String toolName) {
        if ("mcpanel_spec_update".equals(toolName)) return "instances";
        return OPERATIONS.values().stream().filter(operation -> operation.name().equals(toolName))
                .map(Operation::module).findFirst().orElseThrow(() ->
                        new IllegalStateException("MCP 操作缺少模块：" + toolName));
    }

    /** 已有 20 个工具保持参数兼容；缺失操作由同一套网页边界提供。 */
    public static List<PluginAiTool> create(List<Object> controllers, List<PluginAiTool> legacy) {
        Map<String, PluginAiTool> tools = new LinkedHashMap<>();
        legacy.forEach(tool -> putUnique(tools, tool));
        List<Map<String, Object>> coverage = new ArrayList<>();
        Set<String> bound = new HashSet<>();
        for (Object controller : controllers) {
            List<Method> methods = Arrays.stream(controller.getClass().getMethods())
                    .filter(method -> method.isAnnotationPresent(PluginHttpEndpoint.class))
                    .sorted(Comparator.comparing(Method::getName)).toList();
            for (Method method : methods) {
                String key = controller.getClass().getSimpleName() + "." + method.getName();
                if (BOOTSTRAP.equals(key)) continue; // 节点凭注册令牌握手，不能由用户身份代签。
                Operation operation = OPERATIONS.get(key);
                if (operation == null) throw new IllegalStateException("MCP 操作清单缺失：" + key);
                if (!bound.add(key)) throw new IllegalStateException("重复的 MCP 控制器：" + key);
                PluginHttpEndpoint endpoint = method.getAnnotation(PluginHttpEndpoint.class);
                if (!endpoint.path().startsWith("/admin/") && !endpoint.path().startsWith("/me/")) {
                    throw new IllegalStateException("不允许的 MCP 边界：" + key);
                }
                PluginAiTool tool = tools.get(operation.name());
                if (tool == null) {
                    tool = new EndpointTool(controller, method, endpoint, operation);
                    putUnique(tools, tool);
                } else if (!tool.descriptor().permissionCode().equals(endpoint.permission())) {
                    throw new IllegalStateException("MCP 与网页权限不一致：" + operation.name());
                }
                PluginAiToolDescriptor descriptor = tool.descriptor();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", descriptor.name());
                row.put("title", descriptor.title());
                row.put("permission", descriptor.permissionCode());
                row.put("risk", descriptor.risk().name());
                row.put("scope", endpoint.path().startsWith("/me/") ? "current-user" : "admin");
                row.put("inputSchema", descriptor.inputSchema());
                row.put("transport", operation.stream() ? "bounded-event-sample"
                        : operation.binary() ? "base64-chunks" : operation.uploadPart() != null ? "base64-upload" : "json");
                coverage.add(Collections.unmodifiableMap(row));
            }
        }
        Set<String> coveredNames = new HashSet<>();
        coverage.forEach(row -> coveredNames.add((String) row.get("name")));
        for (PluginAiTool tool : legacy) {
            PluginAiToolDescriptor descriptor = tool.descriptor();
            if (coveredNames.contains(descriptor.name())) continue;
            coverage.add(Map.of("name", descriptor.name(), "title", descriptor.title(),
                    "permission", descriptor.permissionCode(), "risk", descriptor.risk().name(),
                    "scope", "admin", "inputSchema", descriptor.inputSchema(), "transport", "json"));
        }
        putUnique(tools, catalogTool(List.copyOf(coverage)));
        return List.copyOf(tools.values());
    }

    private static void putUnique(Map<String, PluginAiTool> tools, PluginAiTool tool) {
        if (tools.putIfAbsent(tool.descriptor().name(), tool) != null) {
            throw new IllegalStateException("重复的 MCP 工具：" + tool.descriptor().name());
        }
    }

    private static PluginAiTool catalogTool(List<Map<String, Object>> coverage) {
        return new PluginAiTool() {
            @Override
            public PluginAiToolDescriptor descriptor() {
                return new PluginAiToolDescriptor("mcpanel_capabilities", "MCP 操作范围",
                        "查看当前调用身份有权使用的 MCPanel 操作、参数和权限。可按 keyword 筛选，includeSchemas=true 返回参数定义。"
                                + "工具缺失、角色/API Key 权限不足、宿主能力关闭和节点不支持是不同原因；先用此工具核对。",
                        "", PluginAiToolRisk.READ, false, TRIGGERS,
                        object(Map.of("keyword", Map.of("type", "string"),
                                "includeSchemas", Map.of("type", "boolean")), List.of()));
            }

            @Override
            public PluginAiToolResult execute(PluginAiExecutionContext context, PluginAiToolCall call) {
                PluginAiToolResult denied = authorize(context, descriptor());
                if (denied != null) return denied;
                McpanelMcpSchema.validate(descriptor().inputSchema(), call.arguments(), "arguments");
                String keyword = String.valueOf(call.arguments().getOrDefault("keyword", "")).toLowerCase(Locale.ROOT);
                boolean schemas = Boolean.TRUE.equals(call.arguments().get("includeSchemas"));
                List<Map<String, Object>> visible = new ArrayList<>();
                for (Map<String, Object> operation : coverage) {
                    if (!context.hasPermission((String) operation.get("permission"))
                            || !context.allowsTool((String) operation.get("name"))) continue;
                    if (!(operation.get("name") + " " + operation.get("title")).toLowerCase(Locale.ROOT).contains(keyword)) continue;
                    Map<String, Object> row = new LinkedHashMap<>(operation);
                    if (!schemas) row.remove("inputSchema");
                    visible.add(row);
                }
                return new PluginAiToolResult("ok", "当前身份可用 " + visible.size() + " 项操作", Map.of(
                        "operations", visible, "total", visible.size(),
                        "excluded", List.of(Map.of("operation", "node/bootstrap", "reason", "节点注册令牌握手，由节点程序执行")),
                        "limits", Map.of("inlineUploadBytes", MAX_TRANSFER_BYTES, "artifactDownloadChunkBytes", 262144,
                                "nodeFileChunkBytes", 98304,
                                "eventSampleMs", 5000, "eventSampleCount", 100,
                                "note", "大文件使用 upload_begin/chunk/commit；目录按相对路径逐文件上传。实时事件为限时采样；终端输入先订阅后执行，避免丢失即时输出。")));
            }
        };
    }

    private record EndpointTool(Object controller, Method method, PluginHttpEndpoint endpoint, Operation operation)
            implements PluginAiTool {
        @Override
        public PluginAiToolDescriptor descriptor() {
            return new PluginAiToolDescriptor(operation.name(), operation.title(), operation.title()
                    + "。路径标识放顶层；筛选/分页放 query；业务参数放 body；文件放 file（base64）。"
                    + (operation.stream() ? " 事件限时采样，非持续订阅，不保证采样间隔内的事件交付。" : "")
                    + (operation.captureMethod() != null ? " 发送前订阅终端输出并随结果返回，sampleMs 控制采样时间。" : ""),
                    endpoint.permission(), operation.readOnly() ? PluginAiToolRisk.READ : PluginAiToolRisk.WRITE,
                    false, TRIGGERS, inputSchema(endpoint, operation));
        }

        @Override
        public PluginAiToolResult execute(PluginAiExecutionContext context, PluginAiToolCall call) {
            PluginAiToolResult denied = authorize(context, descriptor());
            if (denied != null) return denied;
            Map<String, Object> args = call.arguments();
            try {
                McpanelMcpSchema.validate(descriptor().inputSchema(), args, "arguments");
                PluginHttpRequest request = request(endpoint, operation, context, args);
                if (operation.captureMethod() != null) {
                    Method events = controller.getClass().getMethod(operation.captureMethod(), PluginHttpRequest.class);
                    PluginHttpRequest eventRequest = new PluginHttpRequest("GET", request.path(), Map.of(),
                            Map.of("terminalId", List.of(String.valueOf(map(args.get("body")).get("terminalId")))),
                            "{}", request.principal());
                    PluginHttpResponse response = invoke(controller, events, eventRequest);
                    if (response.status() >= 400) return result(response, operation, args);
                    if (!(response.body() instanceof PluginSseStream stream)) throw new IllegalStateException("终端事件流不可用");
                    try (McpanelMcpEventSample sample = new McpanelMcpEventSample(stream, args)) {
                        PluginAiToolResult executed = result(invoke(controller, method, request), operation, args);
                        if (!"ok".equals(executed.action())) return executed;
                        Map<String, Object> payload = new LinkedHashMap<>(executed.payload());
                        payload.put("output", sample.await());
                        return new PluginAiToolResult("ok", operation.title(), payload);
                    }
                }
                PluginHttpResponse response = invoke(controller, method, request);
                if (response.status() < 400 && response.body() instanceof PluginSseStream stream) {
                    try (McpanelMcpEventSample sample = new McpanelMcpEventSample(stream, args)) {
                        Map<String, Object> payload = sample.await();
                        if (payload.containsKey("streamError")) return error(502, "event-stream-failed", (String) payload.get("streamError"));
                        return new PluginAiToolResult("ok", operation.title(), payload);
                    }
                }
                return result(response, operation, args);
            } catch (McpanelBusinessException error) {
                return error(error.httpStatus(), error.code(), error.getMessage());
            } catch (IllegalArgumentException error) {
                return error(400, "invalid-request", error.getMessage());
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("MCP 操作绑定失效", error);
            }
        }
    }

    static Map<String, Object> inputSchema(PluginHttpEndpoint endpoint, Operation operation) {
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        var matcher = PARAMETER.matcher(endpoint.path());
        while (matcher.find()) {
            String name = matcher.group(1);
            properties.put(name, Map.of("type", "string", "minLength", 1, "maxLength", 200,
                    "description", "路径标识；必须使用字符串，禁止数值转换"));
            required.add(name);
        }
        addObject(properties, required, "query", operation.query());
        addObject(properties, required, "body", operation.body());
        if (operation.uploadPart() != null) {
            properties.put("file", object(Map.of("filename", Map.of("type", "string", "minLength", 1),
                    "contentType", Map.of("type", "string"), "contentBase64", Map.of("type", "string",
                            "maxLength", 4 * ((MAX_TRANSFER_BYTES + 2) / 3))), List.of("filename", "contentBase64")));
            required.add("file");
        }
        if (operation.binary()) {
            properties.put("offset", Map.of("type", "integer", "minimum", 0));
            properties.put("length", Map.of("type", "integer", "minimum", 1, "maximum", 262144, "default", 98304));
        }
        if (operation.stream() || operation.captureMethod() != null) {
            properties.put("sampleMs", Map.of("type", "integer", "minimum", 0, "maximum", 5000, "default", 1000));
            properties.put("maxEvents", Map.of("type", "integer", "minimum", 1, "maximum", 100, "default", 50));
        }
        return object(properties, required);
    }

    private static void addObject(Map<String, Object> properties, List<String> required, String name, Map<String, Object> schema) {
        if (schema == null) return;
        properties.put(name, schema);
        if (schema.get("required") instanceof List<?> fields && !fields.isEmpty()) required.add(name);
    }

    static Map<String, Object> object(Map<String, Object> properties, List<String> required) {
        return Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false);
    }

    private static PluginHttpRequest request(PluginHttpEndpoint endpoint, Operation operation,
                                              PluginAiExecutionContext context, Map<String, Object> args) {
        String path = endpoint.path();
        var matcher = PARAMETER.matcher(endpoint.path());
        while (matcher.find()) {
            String value = (String) args.get(matcher.group(1));
            if (value.equals(".") || value.equals("..") || value.chars().anyMatch(ch -> ch < 32 || "/\\%?#".indexOf(ch) >= 0)) {
                throw new IllegalArgumentException("非法路径标识：" + matcher.group(1));
            }
            path = path.replace("{" + matcher.group(1) + "}", value);
        }
        Map<String, List<String>> query = new LinkedHashMap<>();
        map(args.get("query")).forEach((key, value) -> query.put(key, List.of(String.valueOf(value))));
        Map<String, Object> body = new LinkedHashMap<>(map(args.get("body")));
        if (operation.name().equals("mcpanel_instance_create")) body.put("autoStart", false);
        Map<String, PluginHttpPart> parts = new LinkedHashMap<>();
        if (operation.uploadPart() != null) {
            Map<String, Object> file = map(args.get("file"));
            byte[] bytes = Base64.getDecoder().decode((String) file.get("contentBase64"));
            if (bytes.length > MAX_TRANSFER_BYTES) throw new IllegalArgumentException("单次文件内容超过 8MiB，请使用分片上传");
            parts.put(operation.uploadPart(), new PluginHttpPart(operation.uploadPart(), (String) file.get("filename"),
                    String.valueOf(file.getOrDefault("contentType", "application/octet-stream")), bytes));
        }
        try {
            return new PluginHttpRequest(endpoint.method(), path, Map.of(), query,
                    McpanelJson.mapper().writeValueAsString(body), parts, new PluginPrincipal(context.userId(), context.permissions()));
        } catch (IOException error) {
            throw new IllegalArgumentException("参数无法序列化", error);
        }
    }

    private static PluginHttpResponse invoke(Object controller, Method method, PluginHttpRequest request) {
        try {
            return (PluginHttpResponse) method.invoke(controller, request);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof RuntimeException cause) throw cause;
            if (error.getCause() instanceof Error cause) throw cause;
            throw new IllegalStateException("MCP 操作执行失败", error.getCause());
        } catch (IllegalAccessException error) {
            throw new IllegalStateException("MCP 操作不可访问", error);
        }
    }

    private static PluginAiToolResult result(PluginHttpResponse response, Operation operation, Map<String, Object> args) {
        if (response.status() >= 400) {
            Map<String, Object> body = response.body() instanceof Map<?, ?> ? map(response.body()) : Map.of();
            return error(response.status(), String.valueOf(body.getOrDefault("code", "operation-failed")),
                    String.valueOf(body.getOrDefault("message", operation.title() + "失败")));
        }
        if (response.body() instanceof byte[] bytes) {
            int offset = Math.toIntExact(Math.min(((Number) args.getOrDefault("offset", 0)).longValue(), bytes.length));
            int length = ((Number) args.getOrDefault("length", 98304)).intValue();
            int end = Math.min(offset + length, bytes.length);
            return new PluginAiToolResult("ok", operation.title(), Map.of("contentBase64",
                    Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, offset, end)),
                    "offset", offset, "nextOffset", end, "totalBytes", bytes.length, "eof", end == bytes.length));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        if (response.body() instanceof Map<?, ?> data) {
            data.forEach((key, value) -> { if (value != null) payload.put(String.valueOf(key), value); });
        } else if (response.body() != null) payload.put("data", response.body());
        return new PluginAiToolResult("ok", operation.title(), payload);
    }

    static PluginAiToolResult authorize(PluginAiExecutionContext context, PluginAiToolDescriptor descriptor) {
        if (context == null || context.userId() == null) return error(401, "unauthenticated", "MCP 调用缺少已认证用户");
        if (!context.hasPermission(descriptor.permissionCode())) return error(403, "forbidden", "缺少权限：" + descriptor.permissionCode());
        if (!context.allowsTool(descriptor.name())) return error(403, "tool-not-allowed", "当前调用未开放工具：" + descriptor.name());
        return null;
    }

    private static PluginAiToolResult error(int status, String code, String message) {
        // 宿主 MCP bridge 以异常设置 isError；不能仅返回 action=error 后被渲染成成功结果。
        throw new McpanelBusinessException(code, status, message == null ? "操作失败" : message);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value == null ? Map.of() : (Map<String, Object>) value;
    }

    private static Map<String, Operation> loadOperations() {
        try (var input = McpanelMcpRegistry.class.getResourceAsStream("/mcp-operations.json")) {
            if (input == null) throw new IllegalStateException("MCP 操作清单未打包");
            return Collections.unmodifiableMap(McpanelJson.mapper().readValue(input, new TypeReference<LinkedHashMap<String, Operation>>() { }));
        } catch (IOException error) {
            throw new IllegalStateException("MCP 操作清单无法读取", error);
        }
    }
}

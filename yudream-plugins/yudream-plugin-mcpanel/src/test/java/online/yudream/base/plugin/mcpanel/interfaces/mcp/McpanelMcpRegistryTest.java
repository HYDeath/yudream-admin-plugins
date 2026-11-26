package online.yudream.base.plugin.mcpanel.interfaces.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import online.yudream.base.plugin.mcpanel.acceptance.InMemoryDocumentStore;
import online.yudream.base.plugin.mcpanel.application.mcp.McpanelMcpTools;
import online.yudream.base.plugin.mcpanel.application.service.McpanelInstanceAppService;
import online.yudream.base.plugin.mcpanel.application.service.MinecraftLinkService;
import online.yudream.base.plugin.mcpanel.application.service.ServerConfigService;
import online.yudream.base.plugin.mcpanel.domain.aggregate.McpanelInstance;
import online.yudream.base.plugin.mcpanel.domain.McpanelBusinessException;
import online.yudream.base.plugin.mcpanel.domain.aggregate.McpanelNode;
import online.yudream.base.plugin.mcpanel.domain.service.PortAllocator;
import online.yudream.base.plugin.mcpanel.infrastructure.repository.*;
import online.yudream.base.plugin.mcpanel.infrastructure.support.McpanelJson;
import online.yudream.base.plugin.mcpanel.interfaces.controller.*;
import online.yudream.base.plugin.mcpanel.interfaces.http.McpanelInstanceFacade;
import online.yudream.base.plugin.mcpanel.interfaces.http.NodeOpsFacade;
import online.yudream.base.plugin.mcpanel.support.TestStubs;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.*;
import online.yudream.base.plugin.spi.system.ai.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class McpanelMcpRegistryTest {
    private static final String VIEW = "plugin:mcpanel:view";
    private static final String USE = "plugin:mcpanel:use";
    private static final String MANAGE = "plugin:mcpanel:manage";
    private static final List<Class<?>> CONTROLLERS = List.of(McpanelAdminController.class,
            online.yudream.base.plugin.mcpanel.interfaces.controller.McpanelAdminController2.class,
            McpanelCoreController.class, McpanelDeploymentController.class,
            McpanelDockerImageController.class, McpanelInstanceController.class, McpanelNodeOpsController.class,
            McpanelOpsController.class, McpanelP2pController.class, McpanelTrashController.class);
    private final InMemoryDocumentStore documents = new InMemoryDocumentStore();
    private final StoreFixture fixtures = new StoreFixture();
    private McpanelInstanceAppService instances;
    private List<PluginAiTool> legacy;
    private final List<String> nodeMethods = new ArrayList<>();
    private final List<Map<String, Object>> nodePayloads = new ArrayList<>();
    private String tenancyScope;

    private class StoreFixture {
        final DocumentNodeRepository nodes = new DocumentNodeRepository(documents, McpanelJson.mapper());
        final DocumentMcpanelInstanceRepository repository = new DocumentMcpanelInstanceRepository(documents, McpanelJson.mapper());
        final DocumentPortAllocationRepository ports = new DocumentPortAllocationRepository(documents, McpanelJson.mapper());
    }

    @BeforeEach
    void setUp() {
        fixtures.nodes.save(McpanelNode.create("node-1", "节点", "wss://127.0.0.1:9701", "pinned", "a".repeat(64),
                true, "", true, 1L).withReported("0.7.9", "h", "a".repeat(64), 1L));
        instances = new McpanelInstanceAppService(fixtures.repository, fixtures.nodes, fixtures.ports,
                (node, method, payload) -> {
                    nodeMethods.add(method);
                    nodePayloads.add(payload);
                    return CompletableFuture.completedFuture(Map.of("state", "created"));
                }, new PortAllocator(fixtures.ports), (actor, action, type, id, detail, tenant) -> { },
                new McpanelInstanceAppService.TenancyScope() {
                    public boolean canAccess(String scope, McpanelInstance instance) { return "user:5".equals(scope); }
                    public String tenantOf(Object scope, McpanelNode node) { tenancyScope = String.valueOf(scope); return null; }
                }, new MinecraftLinkService(Optional::empty), null);
        ServerConfigService config = new ServerConfigService(new ServerConfigService.InstanceFiles() {
            public Map<String, Object> read(String scope, String id, Map<String, Object> args) { return instances.files(scope, id, "read", args); }
            public Map<String, Object> write(String scope, String id, Map<String, Object> args) { return instances.files(scope, id, "write", args); }
        });
        legacy = McpanelMcpTools.create(instances, config);
    }

    private static PluginAiExecutionContext context(Long userId, List<String> permissions, List<String> allowed) {
        return new PluginAiExecutionContext(userId, String.valueOf(userId), null, null, null, "MCP", null, permissions, allowed);
    }

    private static PluginAiExecutionContext manager() { return context(5L, List.of(VIEW, MANAGE, USE), List.of("*")); }

    private static PluginAiTool tool(List<PluginAiTool> tools, String name) {
        return tools.stream().filter(tool -> name.equals(tool.descriptor().name())).findFirst().orElseThrow();
    }

    private static PluginAiToolResult run(List<PluginAiTool> tools, String name, PluginAiExecutionContext context, Map<String, Object> args) {
        return tool(tools, name).execute(context, new PluginAiToolCall(name, args));
    }

    private static Map<String, Object> createBody(String id) {
        return Map.of("id", id, "nodeId", "node-1", "name", "MCP 测试服", "kind", "paper",
                "image", "eclipse-temurin:21-jre", "command", List.of("java", "-jar", "server.jar"),
                "memoryMb", 1024, "cpuMillis", 0, "diskMb", 2048);
    }

    private List<PluginAiTool> instanceTools() {
        var opener = new McpanelInstanceFacade.OutputEventsOpener() {
            public PluginSseStream open(String node, String instance) { return new TestStream(); }
            public PluginSseStream openTopic(String node, String topic, String key, String value) { return new TestStream(); }
        };
        var facade = new McpanelInstanceFacade(instances, TestStubs.security(), null, null, null, opener,
                null, null, null);
        // 只测试无 SSE 的用例，线程池无任务；测试结束即释放。
        facade.closeOutputPool();
        return McpanelMcpRegistry.create(List.of(new McpanelInstanceController(facade)), legacy);
    }

    @Test
    void modularCreateUsesTheSameScopeZeroCpuAndStoppedState() {
        var tools = McpanelMcpModules.create(instanceTools(), null);
        var context = new PluginAiExecutionContext(5L, "5", null, null, null, "MCP", null,
                List.of(VIEW, MANAGE, USE), List.of("mcpanel_execute"), List.of("mcpanel_execute"));
        var result = run(tools, "mcpanel_execute", context, Map.of("module", "instances",
                "operation", "mcpanel_instance_create", "arguments", Map.of("body", createBody("modular-test"))));
        assertEquals("ok", result.action());
        assertEquals("user:5", tenancyScope);
        assertEquals(List.of("instance.create"), nodeMethods);
        assertFalse(fixtures.repository.findById("modular-test").orElseThrow().autoStart());
        assertEquals(0L, ((Number) nodePayloads.getFirst().get("cpuMillis")).longValue());
        var queryContext = new PluginAiExecutionContext(5L, "5", null, null, null, "MCP", null,
                List.of(VIEW), List.of("mcpanel_query"), List.of());
        var detail = run(tools, "mcpanel_query", queryContext, Map.of("module", "instances",
                "operation", "mcpanel_instance_detail", "arguments", Map.of("instanceId", "modular-test")));
        assertEquals("modular-test", detail.payload().get("id"));
    }

    @Test
    void passwordUnzipForwardsOnlyToAnUpgradedNodeAndPropagatesFailure() {
        fixtures.repository.save(McpanelInstance.create("archive-test", "node-1", "测试", "paper", "1.21", "",
                "eclipse-temurin:21-jre", List.of("java", "-jar", "server.jar"), Map.of(),
                1024, 0, 2048, List.of(), Map.of(), null, "", 1L));
        List<PluginAiTool> tools = instanceTools();
        Map<String, Object> args = Map.of("instanceId", "archive-test", "body",
                Map.of("path", "protected.zip", "dest", "plugins", "password", " secret "));
        var error = assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_file_unzip", manager(), args));
        assertEquals("node.capability.unsupported", error.code());
        assertTrue(nodeMethods.isEmpty());
        fixtures.nodes.save(fixtures.nodes.findById("node-1").orElseThrow().withRuntime(
                online.yudream.base.plugin.mcpanel.domain.enumerate.NodeStatus.ONLINE,
                "0.8.0", "h", "session", List.of("file.unzip", "file.unzip.password"), "v", null, 1L, 1L));
        var result = run(tools, "mcpanel_file_unzip", manager(), args);
        assertEquals("ok", result.action());
        assertEquals(List.of("file.unzip"), nodeMethods);
        assertEquals(" secret ", nodePayloads.getFirst().get("password"));
        assertTrue(!result.payload().containsKey("password"));
    }

    @Test
    void everyControllerEndpointHasAnExplicitOperationAndMatchingPermission() throws Exception {
        Map<String, McpanelMcpRegistry.Operation> operations;
        try (var input = getClass().getResourceAsStream("/mcp-operations.json")) {
            operations = McpanelJson.mapper().readValue(input, new TypeReference<>() { });
        }
        Set<String> actual = new HashSet<>();
        List<Object> controllers = new ArrayList<>();
        for (Class<?> type : CONTROLLERS) {
            var constructor = type.getConstructors()[0];
            controllers.add(constructor.newInstance(new Object[constructor.getParameterCount()]));
            for (var method : type.getMethods()) {
                var endpoint = method.getAnnotation(PluginHttpEndpoint.class);
                if (endpoint == null) continue;
                String key = type.getSimpleName() + "." + method.getName();
                if (key.equals(McpanelMcpRegistry.BOOTSTRAP)) continue;
                actual.add(key);
                assertNotNull(operations.get(key), "未覆盖：" + key);
            }
        }
        assertEquals(actual, operations.keySet(), "已删除端点的工具也必须移除");
        List<PluginAiTool> tools = McpanelMcpRegistry.create(controllers, legacy);
        assertEquals(165, tools.size()); // 163 个操作 + 原 spec_update 兼容工具 + 能力查询。
        assertEquals(165, tools.stream().map(t -> t.descriptor().name()).distinct().count());
        for (Class<?> type : CONTROLLERS) {
            for (var method : type.getMethods()) {
                var endpoint = method.getAnnotation(PluginHttpEndpoint.class);
                String key = type.getSimpleName() + "." + method.getName();
                if (endpoint == null || key.equals(McpanelMcpRegistry.BOOTSTRAP)) continue;
                var operation = operations.get(key);
                var descriptor = tool(tools, operation.name()).descriptor();
                assertEquals(endpoint.permission(), descriptor.permissionCode(), key);
                assertEquals(operation.readOnly() ? PluginAiToolRisk.READ : PluginAiToolRisk.WRITE, descriptor.risk(), key);
                assertTrue(descriptor.allowedTriggers().contains("MCP"), key);
                assertTrue(descriptor.name().length() <= 64, key);
                assertFalse(descriptor.requiresConfirmation(), key);
            }
        }
    }

    @Test
    void createUsesRealScopeAllowsZeroCpuAndNeverStarts() {
        List<PluginAiTool> tools = instanceTools();
        var result = run(tools, "mcpanel_instance_create", manager(), Map.of("body", createBody("9007199254740993")));
        assertEquals("ok", result.action(), result.message());
        assertEquals("9007199254740993", result.payload().get("id"));
        assertEquals("user:5", tenancyScope);
        assertEquals(List.of("instance.create"), nodeMethods);
        assertEquals(0L, ((Number) nodePayloads.getFirst().get("cpuMillis")).longValue());
        assertFalse(fixtures.repository.findById("9007199254740993").orElseThrow().autoStart());
        assertEquals("created", fixtures.repository.findById("9007199254740993").orElseThrow().state());
    }

    @Test
    void createRejectsStartFlagNumericIdsAndCallerSelectedIdentityBeforeNodeCall() {
        List<PluginAiTool> tools = instanceTools();
        for (var entry : Map.<String, Object>of("autoStart", true, "id", 9007199254740993L,
                "nodeId", 12, "tenantId", "other-tenant").entrySet()) {
            Map<String, Object> body = new LinkedHashMap<>(createBody("test"));
            body.put(entry.getKey(), entry.getValue());
            assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_instance_create", manager(), Map.of("body", body)), entry.getKey());
        }
        assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_instance_create", manager(),
                Map.of("body", createBody("test"), "principal", Map.of("userId", "1"))));
        assertTrue(nodeMethods.isEmpty());
    }

    @Test
    void createDeniedForViewerMissingIdentityOrUnlistedTool() {
        List<PluginAiTool> tools = instanceTools();
        for (var context : List.of(context(5L, List.of(VIEW), List.of("*")),
                context(null, List.of("*"), List.of("*")), context(5L, List.of(MANAGE), List.of("mcpanel_instance_list")))) {
            assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_instance_create", context, Map.of("body", createBody("test"))));
        }
        assertTrue(nodeMethods.isEmpty());
    }

    @Test
    void managePermissionDoesNotExpandInstanceDataScope() {
        List<PluginAiTool> tools = instanceTools();
        assertEquals("ok", run(tools, "mcpanel_instance_create", manager(), Map.of("body", createBody("private"))).action());
        nodeMethods.clear();
        var otherUser = context(6L, List.of(VIEW, MANAGE), List.of("*"));
        assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_file_download", otherUser,
                Map.of("instanceId", "private", "query", Map.of("path", "server.properties"))));
        assertTrue(nodeMethods.isEmpty());
    }

    @Test
    void capabilitiesOnlyListOperationsAvailableToTheCallingIdentityAndIncludeAliases() {
        List<PluginAiTool> tools = instanceTools();
        var viewer = context(5L, List.of(VIEW), List.of("*"));
        var result = run(tools, "mcpanel_capabilities", viewer, Map.of());
        assertTrue(result.payload().toString().contains("mcpanel_instance_detail"));
        assertFalse(result.payload().toString().contains("mcpanel_instance_create"));
        assertFalse(result.payload().toString().contains("inputSchema"));
        var allowed = context(5L, List.of(MANAGE), List.of("mcpanel_capabilities", "mcpanel_instance_create"));
        var limited = run(tools, "mcpanel_capabilities", allowed, Map.of("includeSchemas", true));
        assertEquals(1, limited.payload().get("total"));
        assertTrue(limited.payload().toString().contains("inputSchema"));
        var aliases = run(tools, "mcpanel_capabilities", manager(), Map.of("keyword", "spec_update"));
        assertEquals(1, aliases.payload().get("total"));
    }

    @Test
    void binaryMultipartAndDownloadChunksPreserveBytes() {
        var controller = new McpanelAdminController2();
        List<PluginAiTool> tools = McpanelMcpRegistry.create(List.of(controller), List.of());
        byte[] input = {0, (byte) 255, 11, 12};
        var uploaded = run(tools, "mcpanel_artifact_upload", manager(), Map.of("file", Map.of(
                "filename", "插件.jar", "contentBase64", Base64.getEncoder().encodeToString(input))));
        assertEquals("ok", uploaded.action());
        assertArrayEquals(input, controller.request.parts().get("file").data());
        assertEquals(5L, controller.request.principal().userId());
        assertEquals(List.of(VIEW, MANAGE, USE), controller.request.principal().permissions());
        var downloaded = run(tools, "mcpanel_artifact_download", manager(),
                Map.of("query", Map.of("fileId", "a/b"), "offset", 1, "length", 2));
        assertEquals(Base64.getEncoder().encodeToString(new byte[]{(byte) 255, 11}), downloaded.payload().get("contentBase64"));
        assertEquals(3, downloaded.payload().get("nextOffset"));
        assertEquals(false, downloaded.payload().get("eof"));
        assertEquals("a/b", controller.request.query().get("fileId").getFirst());
        assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_artifact_download", manager(),
                Map.of("query", Map.of("fileId", "a/b"), "length", 262145)));
    }

    @Test
    void pathInjectionAndInvalidBase64NeverReachBoundary() {
        List<PluginAiTool> tools = instanceTools();
        for (String id : List.of("../other", "other%2Fstart", ".", "x?purge=true", "x\\other")) {
            assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_file_download", manager(),
                    Map.of("instanceId", id, "query", Map.of("path", "test"))));
        }
        assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_file_upload", manager(), Map.of("instanceId", "test",
                "query", Map.of("path", "test"), "file", Map.of("filename", "x", "contentBase64", "***"))));
        assertTrue(nodeMethods.isEmpty());
    }

    @Test
    void terminalSubscribesBeforeSendingAndAlwaysUnsubscribes() {
        TestStream stream = new TestStream();
        var control = new TestStubs.RecordingControlPlane() {
            @Override
            public CompletableFuture<Map<String, Object>> call(String node, String method, Map<String, Object> body) {
                assertEquals("node.terminal.input", method);
                assertNotNull(stream.subscriber, "必须先订阅再发送命令");
                stream.subscriber.send("node.terminal.output", Map.of("data", "immediate output"));
                return CompletableFuture.completedFuture(Map.of("sent", true));
            }
        };
        var facade = new NodeOpsFacade(fixtures.nodes, control, (node, type, key, value) -> stream);
        var controller = new McpanelNodeOpsController(facade, TestStubs.security());
        var tools = McpanelMcpRegistry.create(List.of(controller), List.of());
        var result = run(tools, "mcpanel_node_terminal_input", context(5L, List.of(USE), List.of("*")),
                Map.of("nodeId", "node-1", "body", Map.of("terminalId", "term-1", "data", "pwd\n"), "sampleMs", 0));
        assertEquals("ok", result.action(), result.message());
        assertTrue(result.payload().toString().contains("immediate output"));
        assertEquals(1, stream.unsubscribed);
        assertNull(stream.subscriber);
    }

    @Test
    void eventSampleBoundsFramesAndCleansUpAfterSubscriptionFailure() {
        TestStream stream = new TestStream();
        try (var sample = new McpanelMcpEventSample(stream, Map.of("sampleMs", 0, "maxEvents", 1))) {
            stream.subscriber.send("node.stats", Map.of("id", "1"));
            stream.subscriber.send("node.stats", Map.of("id", "2"));
            var result = sample.await();
            assertEquals(1, ((List<?>) result.get("events")).size());
            assertEquals(true, result.get("truncated"));
        }
        assertEquals(1, stream.unsubscribed);
        var failing = new TestStream() {
            @Override public void subscribe(Subscriber subscriber) { super.subscribe(subscriber); throw new IllegalStateException("offline"); }
        };
        assertThrows(IllegalStateException.class, () -> new McpanelMcpEventSample(failing, Map.of()));
        assertEquals(1, failing.unsubscribed);
    }

    public static class McpanelAdminController2 {
        PluginHttpRequest request;
        @PluginHttpEndpoint(method = "POST", path = "/admin/artifacts", permission = MANAGE)
        public PluginHttpResponse uploadArtifact(PluginHttpRequest request) { this.request = request; return PluginHttpResponse.ok(Map.of("uploaded", true)); }
        @PluginHttpEndpoint(method = "GET", path = "/admin/artifacts/download", permission = MANAGE)
        public PluginHttpResponse downloadArtifact(PluginHttpRequest request) {
            this.request = request;
            return new PluginHttpResponse(200, Map.of(), "application/octet-stream", new byte[]{0, (byte) 255, 11, 12}, false);
        }
    }

    private static class TestStream implements PluginSseStream {
        Subscriber subscriber;
        int unsubscribed;
        public void subscribe(Subscriber subscriber) { this.subscriber = subscriber; }
        public void unsubscribe(Subscriber subscriber) { assertSame(this.subscriber, subscriber); this.subscriber = null; unsubscribed++; }
    }
}

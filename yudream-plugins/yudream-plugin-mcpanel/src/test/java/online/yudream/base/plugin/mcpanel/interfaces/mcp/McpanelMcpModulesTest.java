package online.yudream.base.plugin.mcpanel.interfaces.mcp;

import online.yudream.base.plugin.mcpanel.application.mcp.McpanelMcpTools;
import online.yudream.base.plugin.mcpanel.domain.McpanelBusinessException;
import online.yudream.base.plugin.mcpanel.infrastructure.support.McpanelJson;
import online.yudream.base.plugin.mcpanel.interfaces.controller.*;
import online.yudream.base.plugin.spi.system.ai.*;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class McpanelMcpModulesTest {
    private static final String VIEW = "plugin:mcpanel:view";
    private static final String MANAGE = "plugin:mcpanel:manage";
    private static final List<String> ENTRIES = List.of("mcpanel_modules", "mcpanel_tools", "mcpanel_query", "mcpanel_execute");

    private static List<PluginAiTool> allTools() throws Exception {
        List<Object> controllers = new ArrayList<>();
        for (Class<?> type : List.of(McpanelAdminController.class, McpanelAdminController2.class,
                McpanelCoreController.class, McpanelDeploymentController.class, McpanelDockerImageController.class,
                McpanelInstanceController.class, McpanelNodeOpsController.class, McpanelOpsController.class,
                McpanelP2pController.class, McpanelTrashController.class)) {
            var constructor = type.getConstructors()[0];
            controllers.add(constructor.newInstance(new Object[constructor.getParameterCount()]));
        }
        return McpanelMcpRegistry.create(controllers, McpanelMcpTools.create(null, null));
    }

    private static PluginAiExecutionContext context(Long id, List<String> permissions, List<String> allowed, boolean write) {
        return new PluginAiExecutionContext(id, String.valueOf(id), "connection", "channel", "message", "MCP", "trace",
                permissions, allowed, write ? List.of("mcpanel_execute") : List.of());
    }

    private static PluginAiExecutionContext manager() { return context(5L, List.of("*"), ENTRIES, true); }

    private static PluginAiToolResult run(List<PluginAiTool> tools, String name, PluginAiExecutionContext context, Map<String, Object> args) {
        return tools.stream().filter(tool -> tool.descriptor().name().equals(name)).findFirst().orElseThrow()
                .execute(context, new PluginAiToolCall(name, args));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(PluginAiToolResult result, String key) {
        return (List<Map<String, Object>>) result.payload().get(key);
    }

    @Test
    void defaultsExposeOnlyFourSmallSchemasAndLegacyKeepsTheOriginalDirectory() throws Exception {
        List<PluginAiTool> all = allTools();
        assertEquals(165, all.size());
        List<PluginAiTool> modular = McpanelMcpModules.create(all, null);
        assertEquals(ENTRIES, modular.stream().map(tool -> tool.descriptor().name()).toList());
        assertEquals(PluginAiToolRisk.WRITE, modular.getLast().descriptor().risk());
        assertTrue(modular.stream().allMatch(tool -> tool.descriptor().allowedTriggers().contains("MCP")));
        assertTrue(McpanelJson.mapper().writeValueAsString(modular.stream().map(PluginAiTool::descriptor).toList()).length() < 6500);
        assertEquals(all, McpanelMcpModules.create(all, "legacy"));
        assertEquals(4, McpanelMcpModules.create(all, "modular").size());
        assertThrows(IllegalArgumentException.class, () -> McpanelMcpModules.create(all, "everything"));
    }

    @Test
    void moduleIndexIsCompactAndEveryBusinessOperationCanBeDiscoveredWithPagination() throws Exception {
        List<PluginAiTool> modular = McpanelMcpModules.create(allTools(), null);
        var index = run(modular, "mcpanel_modules", manager(), Map.of());
        assertEquals(11, rows(index, "modules").size());
        assertFalse(index.payload().toString().contains("inputSchema"));
        Set<String> discovered = new HashSet<>();
        for (Map<String, Object> module : rows(index, "modules")) {
            int offset = 0;
            do {
                var page = run(modular, "mcpanel_tools", manager(), Map.of("module", module.get("module"), "offset", offset));
                var operations = rows(page, "operations");
                assertTrue(operations.size() <= 5);
                for (var operation : operations) {
                    assertTrue(operation.containsKey("inputSchema"));
                    assertTrue(discovered.add((String) operation.get("name")));
                }
                if (!Boolean.TRUE.equals(page.payload().get("hasMore"))) break;
                int next = (int) page.payload().get("nextOffset");
                assertTrue(next > offset);
                offset = next;
            } while (true);
        }
        assertEquals(164, discovered.size());
        assertTrue(discovered.containsAll(List.of("mcpanel_instance_create", "mcpanel_instance_copy", "mcpanel_deployment_rollback", "mcpanel_ce_install", "mcpanel_spec_update")));
        var exact = run(modular, "mcpanel_tools", manager(), Map.of("module", "files", "name", "mcpanel_file_unzip"));
        assertEquals(1, rows(exact, "operations").size());
        assertTrue(exact.payload().toString().contains("password"));
        assertTrue(rows(run(modular, "mcpanel_tools", manager(), Map.of("module", "files", "offset", Long.MAX_VALUE)), "operations").isEmpty());
        for (var bad : List.<Map<String, Object>>of(Map.of("module", "files", "limit", 11), Map.of("module", "*"), Map.of("module", "files", "offset", -1))) {
            assertThrows(McpanelBusinessException.class, () -> run(modular, "mcpanel_tools", manager(), bad));
        }
    }

    @Test
    void discoveryHonorsPermissionsAndEntryWhitelistWithoutCrossCallerState() throws Exception {
        List<PluginAiTool> modular = McpanelMcpModules.create(allTools(), null);
        var viewer = context(6L, List.of(VIEW), ENTRIES, false);
        var readOnlyEntry = context(7L, List.of("*"), List.of("mcpanel_modules", "mcpanel_tools", "mcpanel_query"), false);
        var viewerPageResult = run(modular, "mcpanel_tools", viewer, Map.of("module", "instances", "limit", 10));
        assertTrue(rows(viewerPageResult, "operations").stream().allMatch(row -> VIEW.equals(row.get("permission"))));
        assertFalse(viewerPageResult.payload().toString().contains("mcpanel_instance_create"));
        var readOnlyPage = run(modular, "mcpanel_tools", readOnlyEntry, Map.of("module", "instances", "limit", 10));
        assertTrue(rows(readOnlyPage, "operations").stream().allMatch(row -> "mcpanel_query".equals(row.get("callTool"))));
        var personal = context(8L, List.of(), ENTRIES, false);
        for (var module : rows(run(modular, "mcpanel_modules", personal, Map.of()), "modules")) {
            var personalPage = run(modular, "mcpanel_tools", personal, Map.of("module", module.get("module"), "limit", 10));
            assertTrue(rows(personalPage, "operations").stream().allMatch(row -> ((String) row.get("permission")).isBlank()));
        }
        var denied = context(9L, List.of("*"), List.of("mcpanel_query"), false);
        assertThrows(McpanelBusinessException.class, () -> run(modular, "mcpanel_modules", denied, Map.of()));
        var anonymous = context(null, List.of("*"), ENTRIES, true);
        assertThrows(McpanelBusinessException.class, () -> run(modular, "mcpanel_modules", anonymous, Map.of()));
        var managerPage = CompletableFuture.supplyAsync(() -> run(modular, "mcpanel_tools", manager(), Map.of("module", "instances", "name", "mcpanel_instance_create")));
        var viewerPage = CompletableFuture.supplyAsync(() -> run(modular, "mcpanel_tools", viewer, Map.of("module", "instances", "name", "mcpanel_instance_create")));
        assertEquals(1, rows(managerPage.join(), "operations").size());
        assertTrue(rows(viewerPage.join(), "operations").isEmpty());
    }

    @Test
    void dispatchNarrowsDelegationAndRejectsWrongRiskModuleSchemaPermissionOrWriteGrant() {
        AtomicReference<PluginAiExecutionContext> called = new AtomicReference<>();
        AtomicReference<Map<String, Object>> payload = new AtomicReference<>();
        PluginAiTool target = new PluginAiTool() {
            public PluginAiToolDescriptor descriptor() {
                return new PluginAiToolDescriptor("mcpanel_instance_create", "创建", "创建", MANAGE,
                        PluginAiToolRisk.WRITE, false, Set.of("MCP"), McpanelMcpRegistry.object(Map.of("id", Map.of("type", "string")), List.of("id")));
            }
            public PluginAiToolResult execute(PluginAiExecutionContext context, PluginAiToolCall call) {
                called.set(context); payload.set(call.arguments());
                return new PluginAiToolResult("ok", "created", Map.of("id", call.arguments().get("id")));
            }
        };
        var tools = McpanelMcpModules.create(List.of(target), null);
        Map<String, Object> args = Map.of("module", "instances", "operation", "mcpanel_instance_create", "arguments", Map.of("id", "9007199254740993"));
        assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_query", manager(), args));
        assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_execute", context(5L, List.of("*"), ENTRIES, false), args));
        assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_execute", context(5L, List.of(VIEW), ENTRIES, true), args));
        for (Map<String, Object> invalid : List.<Map<String, Object>>of(
                Map.of("module", "files", "operation", "mcpanel_instance_create", "arguments", Map.of("id", "x")),
                Map.of("module", "instances", "operation", "mcpanel_instance_create", "arguments", Map.of("id", 12)),
                Map.of("module", "instances", "operation", "mcpanel_instance_create", "arguments", Map.of("id", "x"), "principal", Map.of("userId", "1")),
                Map.of("module", "instances", "operation", "mcpanel_capabilities"))) {
            assertThrows(McpanelBusinessException.class, () -> run(tools, "mcpanel_execute", manager(), invalid));
        }
        assertNull(called.get(), "所有拒绝必须发生在调用目标前");
        assertEquals("ok", run(tools, "mcpanel_execute", manager(), args).action());
        assertEquals(5L, called.get().userId());
        assertEquals(manager().permissions(), called.get().permissions());
        assertEquals("trace", called.get().traceId());
        assertEquals(List.of("mcpanel_instance_create"), called.get().allowedToolNames());
        assertEquals(List.of("mcpanel_instance_create"), called.get().grantedWriteToolNames());
        assertEquals(Map.of("id", "9007199254740993"), payload.get());
        assertEquals(ENTRIES, manager().allowedToolNames());
    }
}

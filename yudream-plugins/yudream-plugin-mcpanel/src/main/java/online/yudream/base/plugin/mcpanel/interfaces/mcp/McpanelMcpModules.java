package online.yudream.base.plugin.mcpanel.interfaces.mcp;

import online.yudream.base.plugin.mcpanel.domain.McpanelBusinessException;
import online.yudream.base.plugin.spi.system.ai.*;

import java.util.*;

/**
 * 无会话的渐进式工具发现。只把四个入口注册给宿主，操作 schema 按模块分页读取。
 * 每次调用独立解析目标并复检权限；不动态更改全局注册，不保存调用者的加载状态。
 */
public final class McpanelMcpModules {
    private static final Set<String> TRIGGERS = Set.of("MENTION", "MCP");
    private static final String MODULES = "mcpanel_modules";
    private static final String TOOLS = "mcpanel_tools";
    private static final String QUERY = "mcpanel_query";
    private static final String EXECUTE = "mcpanel_execute";

    private record Module(String code, String title, String description) { }

    private static final List<Module> MODULE_LIST = List.of(
            new Module("instances", "实例", "实例创建、规格、启停、控制台、日志与监控"),
            new Module("files", "实例文件", "浏览、读写、压缩、密码解压、分片上传与 SFTP"),
            new Module("deployments", "测试与发布", "复制测试服、覆盖预览、部署、回退与 CE 资源安装"),
            new Module("backups", "备份与回收站", "备份、恢复、备份策略与回收站"),
            new Module("nodes", "节点", "节点管理、注册令牌、连接、节点终端与主机文件"),
            new Module("docker", "容器与镜像", "镜像目录、拉取、删除与容器查询"),
            new Module("network", "网络", "端口、P2P、代理组、域名与入口路由"),
            new Module("configuration", "配置", "服务端配置、面板设置与插件联动"),
            new Module("software", "服务端与资源", "核心版本、模板、快速开始、整合包、制品与资源贡献"),
            new Module("automation", "任务与同步", "任务状态、计划任务、事件任务与同步联动"),
            new Module("audit", "审计", "审计查询、导出与清理"));
    private static final List<String> MODULE_CODES = MODULE_LIST.stream().map(Module::code).toList();

    private final Map<String, PluginAiTool> operations;

    private McpanelMcpModules(List<PluginAiTool> tools) {
        Map<String, PluginAiTool> indexed = new TreeMap<>();
        for (PluginAiTool tool : tools) {
            String name = tool.descriptor().name();
            if ("mcpanel_capabilities".equals(name)) continue;
            if (!tool.descriptor().allowedTriggers().contains("MCP")
                    || tool.descriptor().requiresConfirmation()
                    || !Set.of(PluginAiToolRisk.READ, PluginAiToolRisk.WRITE).contains(tool.descriptor().risk())) {
                throw new IllegalStateException("不允许委派的 MCP 操作：" + name);
            }
            if (!MODULE_CODES.contains(McpanelMcpRegistry.moduleOf(name))) {
                throw new IllegalStateException("未知 MCP 模块：" + name);
            }
            if (indexed.putIfAbsent(name, tool) != null) throw new IllegalStateException("重复 MCP 操作：" + name);
        }
        operations = Collections.unmodifiableMap(indexed);
    }

    /** legacy 保留原目录及工具名；默认 modular 只注册四个入口。模式在插件启动时读取。 */
    public static List<PluginAiTool> create(List<PluginAiTool> tools, String mode) {
        if (mode != null && "legacy".equalsIgnoreCase(mode.trim())) return List.copyOf(tools);
        if (mode != null && !mode.isBlank() && !"modular".equalsIgnoreCase(mode.trim())) {
            throw new IllegalArgumentException("YUDREAM_MCPANEL_MCP_MODE 只支持 modular 或 legacy");
        }
        var modules = new McpanelMcpModules(tools);
        return List.of(modules.new Entry(MODULES), modules.new Entry(TOOLS),
                modules.new Entry(QUERY), modules.new Entry(EXECUTE));
    }

    private final class Entry implements PluginAiTool {
        private final String name;
        private Entry(String name) { this.name = name; }

        @Override
        public PluginAiToolDescriptor descriptor() {
            String title = switch (name) {
                case MODULES -> "MCPanel 模块目录";
                case TOOLS -> "读取模块操作参数";
                case QUERY -> "查询 MCPanel 模块";
                default -> "执行 MCPanel 模块操作";
            };
            String description = switch (name) {
                case MODULES -> "先查看有权使用的业务模块及操作数量；不返回全部操作参数。";
                case TOOLS -> "按 module 读取操作名称及参数，可按 keyword 搜索。默认每页 5 项、最多 10 项；name 精确查询单项。";
                case QUERY -> "调用已由 mcpanel_tools 发现的只读操作。传 module、operation 及其 arguments；不能执行写操作。";
                default -> "调用已由 mcpanel_tools 发现的写操作。传 module、operation 及其 arguments；须授权本工具且具备目标操作权限。";
            };
            return new PluginAiToolDescriptor(name, title, description, "",
                    EXECUTE.equals(name) ? PluginAiToolRisk.WRITE : PluginAiToolRisk.READ,
                    false, TRIGGERS, schema(name));
        }

        @Override
        public PluginAiToolResult execute(PluginAiExecutionContext context, PluginAiToolCall call) {
            McpanelMcpRegistry.authorize(context, descriptor());
            Map<String, Object> args = call.arguments();
            try {
                McpanelMcpSchema.validate(descriptor().inputSchema(), args, "arguments");
                return switch (name) {
                    case MODULES -> index(context);
                    case TOOLS -> discover(context, args);
                    default -> invoke(context, args, EXECUTE.equals(name));
                };
            } catch (IllegalArgumentException error) {
                throw McpanelBusinessException.invalid(error.getMessage());
            }
        }
    }

    private static Map<String, Object> schema(String name) {
        if (MODULES.equals(name)) return McpanelMcpRegistry.object(Map.of(), List.of());
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("module", Map.of("type", "string", "enum", MODULE_CODES));
        if (TOOLS.equals(name)) {
            properties.put("keyword", Map.of("type", "string", "maxLength", 200));
            properties.put("name", Map.of("type", "string", "maxLength", 64));
            properties.put("offset", Map.of("type", "integer", "minimum", 0));
            properties.put("limit", Map.of("type", "integer", "minimum", 1, "maximum", 10, "default", 5));
            properties.put("includeSchemas", Map.of("type", "boolean", "default", true));
            return McpanelMcpRegistry.object(properties, List.of("module"));
        }
        properties.put("operation", Map.of("type", "string", "minLength", 1, "maxLength", 64));
        properties.put("arguments", Map.of("type", "object", "additionalProperties", true));
        return McpanelMcpRegistry.object(properties, List.of("module", "operation"));
    }

    private List<PluginAiTool> visible(PluginAiExecutionContext context, String module) {
        return operations.values().stream()
                .filter(tool -> context.hasPermission(tool.descriptor().permissionCode()))
                .filter(tool -> context.allowsTool(tool.descriptor().risk() == PluginAiToolRisk.READ ? QUERY : EXECUTE))
                .filter(tool -> McpanelMcpRegistry.moduleOf(tool.descriptor().name()).equals(module))
                .toList();
    }

    private PluginAiToolResult index(PluginAiExecutionContext context) {
        List<Map<String, Object>> modules = new ArrayList<>();
        for (Module module : MODULE_LIST) {
            List<PluginAiTool> visible = visible(context, module.code());
            if (visible.isEmpty()) continue;
            long reads = visible.stream().filter(tool -> tool.descriptor().risk() == PluginAiToolRisk.READ).count();
            modules.add(Map.of("module", module.code(), "title", module.title(), "description", module.description(),
                    "operations", visible.size(), "queries", reads, "writes", visible.size() - reads));
        }
        return new PluginAiToolResult("ok", "按需选择模块，再读取所需操作的参数", Map.of(
                "modules", modules, "discoveryTool", TOOLS, "queryTool", QUERY, "executeTool", EXECUTE,
                "defaultPageSize", 5, "maxPageSize", 10));
    }

    private PluginAiToolResult discover(PluginAiExecutionContext context, Map<String, Object> args) {
        String module = (String) args.get("module");
        String keyword = ((String) args.getOrDefault("keyword", "")).toLowerCase(Locale.ROOT);
        String name = (String) args.getOrDefault("name", "");
        List<PluginAiTool> matches = visible(context, module).stream()
                .filter(tool -> name.isEmpty() || tool.descriptor().name().equals(name))
                .filter(tool -> (tool.descriptor().name() + " " + tool.descriptor().title())
                        .toLowerCase(Locale.ROOT).contains(keyword)).toList();
        int offset = (int) Math.min(((Number) args.getOrDefault("offset", 0)).longValue(), matches.size());
        int limit = ((Number) args.getOrDefault("limit", 5)).intValue();
        int end = Math.min(offset + limit, matches.size());
        boolean schemas = !Boolean.FALSE.equals(args.get("includeSchemas"));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (PluginAiTool tool : matches.subList(offset, end)) {
            PluginAiToolDescriptor descriptor = tool.descriptor();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", descriptor.name());
            row.put("title", descriptor.title());
            row.put("permission", descriptor.permissionCode());
            row.put("callTool", descriptor.risk() == PluginAiToolRisk.READ ? QUERY : EXECUTE);
            if (schemas) row.put("inputSchema", descriptor.inputSchema());
            rows.add(row);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("module", module);
        payload.put("operations", rows);
        payload.put("total", matches.size());
        payload.put("hasMore", end < matches.size());
        if (end < matches.size()) payload.put("nextOffset", end);
        return new PluginAiToolResult("ok", "返回 " + rows.size() + " 项操作参数", payload);
    }

    @SuppressWarnings("unchecked")
    private PluginAiToolResult invoke(PluginAiExecutionContext context, Map<String, Object> args, boolean write) {
        String name = (String) args.get("operation");
        PluginAiTool target = operations.get(name);
        if (target == null || !McpanelMcpRegistry.moduleOf(name).equals(args.get("module"))) {
            throw McpanelBusinessException.invalid("模块中没有此操作，请先调用 mcpanel_tools");
        }
        PluginAiToolDescriptor descriptor = target.descriptor();
        if (write != (descriptor.risk() == PluginAiToolRisk.WRITE)) {
            throw McpanelBusinessException.invalid("只读操作使用 mcpanel_query，写操作使用 mcpanel_execute");
        }
        if (write && !context.grantsWriteTool(EXECUTE)) {
            throw new McpanelBusinessException("tool-not-authorized", 403, "本次调用尚未授权 mcpanel_execute 写操作");
        }
        if (!context.hasPermission(descriptor.permissionCode())) {
            throw new McpanelBusinessException("forbidden", 403, "缺少权限：" + descriptor.permissionCode());
        }
        Map<String, Object> arguments = (Map<String, Object>) args.getOrDefault("arguments", Map.of());
        McpanelMcpSchema.validate(descriptor.inputSchema(), arguments, "arguments.arguments");
        // 外层入口已获授权。只向目标委派一次调用，沿用可信身份/权限且不授予其他内部工具。
        PluginAiExecutionContext delegated = new PluginAiExecutionContext(context.userId(), context.platformUserId(),
                context.connectionId(), context.channelId(), context.messageId(), context.trigger(), context.traceId(),
                context.permissions(), List.of(name), write ? List.of(name) : List.of());
        return target.execute(delegated, new PluginAiToolCall(name, arguments));
    }
}

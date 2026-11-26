# MCPanel MCP 模块化调用

MCPanel 1.0.0 默认只注册 4 个工具。先选择业务模块，按需获取操作参数，再查询或执行。完整的 163 个用户端点与旧规格更新别名仍由内部操作表覆盖，初始化目录不再携带全部操作的 schema。

## 默认入口

| 工具 | 用途 |
| --- | --- |
| `mcpanel_modules` | 返回当前身份可用的模块简介与操作数量，不返回操作 schema |
| `mcpanel_tools` | 按模块搜索/分页读取操作参数，默认每页 5 项、最多 10 项；`name` 精确定位单项 |
| `mcpanel_query` | 调用只读操作，拒绝写操作 |
| `mcpanel_execute` | 调用写操作，要求本次写授权及目标业务权限 |

模块有：`instances` 实例，`files` 实例文件，`deployments` 测试与发布，`backups` 备份与回收站，`nodes` 节点，`docker` 容器与镜像，`network` 网络，`configuration` 配置，`software` 服务端与资源，`automation` 任务与同步，`audit` 审计。

模块目录和操作查询按调用身份的权限与入口工具白名单过滤。模块参数每次独立读取，不改变其他客户端的目录，不保存全局加载状态。需要下一页时使用结果中的 `nextOffset`；`includeSchemas: false` 可只读取简要操作列表。

## 示例：创建停止状态的实例

依次调用以下工具；节点、镜像和规格从当前可用资源中选择。所有标识使用字符串。

1. `mcpanel_modules`，参数 `{}`，确认可用模块。
2. `mcpanel_tools`，参数：

```json
{
  "module": "instances",
  "name": "mcpanel_instance_create"
}
```

3. 按返回的 `inputSchema` 调用 `mcpanel_execute`：

```json
{
  "module": "instances",
  "operation": "mcpanel_instance_create",
  "arguments": {
    "body": {
      "id": "test-instance",
      "nodeId": "selected-node-id",
      "name": "测试服",
      "kind": "paper",
      "image": "eclipse-temurin:21-jre",
      "command": ["java", "-jar", "server.jar"],
      "memoryMb": 2048,
      "cpuMillis": 0,
      "diskMb": 8192
    }
  }
}
```

创建强制 `autoStart=false`，拒绝传入 `true`。启动使用单独的实例启动操作。CPU `0` 表示不限额，节点也需支持该规格。

## 操作参数与安全边界

- `operation` 必须是 `mcpanel_tools` 返回的内部操作名，且属于所选模块。
- 目标操作参数整体放在 `arguments` 中。原有扁平参数保留；新增操作通常为路径标识放顶层、分页放 `query`、业务字段放 `body`、文件放 `file`。以操作 schema 为准。
- 例如密码解压：向 `mcpanel_execute` 传 `{module: "files", operation: "mcpanel_file_unzip", arguments: {instanceId: "...", body: {path: "protected.zip", dest: "plugins", password: "..."}}}`。
- 查询入口不能调用写操作，写入口不能冒充只读查询。宿主按调用点授权 `mcpanel_execute`，内部只向本次选中的操作委派权限，不授予其他工具。
- 入口工具白名单决定可以发现、查询或执行哪些类型的调用；目标操作仍逐次检查原 `view/use/manage` 权限。身份、owner、scope 仍由可信上下文推导，不能在参数中指定。
- 宿主 MCP 能力开关、API Key 权限、节点在线状态、节点能力、维护锁继续生效。`/me` 仍只处理当前用户数据。
- `node/bootstrap` 由节点携注册令牌握手，不经用户 MCP 代签；签发注册令牌的管理操作在 `nodes` 模块。

## 从原工具目录迁移

1.0.0 改变默认 MCP 工具目录，按 MAJOR 升版。现有直接调用 `mcpanel_instance_*`、`mcpanel_file_*` 等工具的客户端需改用上述模块入口，并重新读取工具目录。

需要保留原调用方式时，在宿主进程设置环境变量 `YUDREAM_MCPANEL_MCP_MODE=legacy` 后重启宿主。兼容模式恢复原来的 165 个工具及其参数形式，包括 `mcpanel_capabilities`。默认值为 `modular`；移除变量或设为 `modular` 可使用四入口模式。未知值会拒绝加载，避免意外暴露完整工具目录。

MCP URL 仍为 `/api/mcp/mcpanel`，也可经完整端点 `/api/mcp` 使用。无需新增宿主 SPI 契约。

## 传输与运行限制

- 内联文件最多 8MiB，格式为 `file: {filename, contentBase64, contentType?}`。实例大文件使用 `files` 模块的上传开始/分片/提交/取消操作；目录按相对路径逐文件上传。
- 节点文件块最多 96KiB；旧版读操作支持偏移，写入超过单块时自动拆分。制品下载返回 base64，支持 `offset/length`，单次最多 256KiB。
- CE 包经内联上传解析，上限 8MiB；网页上传上限不能直接等同于 MCP 内联上限。
- 实时事件最多返回 5 秒、100 事件、256KiB 的采样，结束释放订阅。终端输入先订阅输出再发送命令；不提供持续订阅及采样间隔内的历史重放。
- 密码解压需节点 0.8.0 的 `file.unzip.password` 能力，密码保留首尾空格。先暂存并校验全部数据，密码或数据校验失败不写目标文件；发布逐文件替换，文件系统错误不承诺整目录回滚。解压后最多 4GiB、200000 项。

测试服复制、实例覆盖与 CE 包规范见 [资源包与实例部署](mcpanel-resource-packages.md)。

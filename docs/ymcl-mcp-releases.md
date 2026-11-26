# YMCL MCP 客户端发布与测试服

实现版本：YMCL Adapter 0.20.0、Minecraft Server 1.15.0。MCP 端点为 `/api/mcp/ymcl-adapter`，与 MCPanel 的端点独立；沿用宿主 API Key / OAuth / 登录会话认证。

## 工具

| 工具 | 用途 |
| --- | --- |
| `ymcl_pack_list` | 发布管理包列表，page/size 分页 |
| `ymcl_pack_versions` | packId 对应版本，可筛 channel |
| `ymcl_pack_manifest` | 版本文件清单，文件列表分页 |
| `ymcl_pack_metadata_save` | 包名、说明、图标、默认渠道 |
| `ymcl_server_list` | 发布管理服务器与绑定，page/size 分页 |
| `ymcl_server_binding_save` | 必装包、可选包、渠道、固定版本、更新策略 |
| `ymcl_pack_version_yank` | 撤回已有版本 |
| `ymcl_upload_begin` | 以文件名、字节数、SHA-256 创建上传 |
| `ymcl_upload_chunk` | 按 offset 顺序上传 Base64 分片 |
| `ymcl_upload_status` | 查询续传位置 |
| `ymcl_upload_abort` | 清理本人暂存上传 |
| `ymcl_pack_publish` | 使用 uploadId 发布完整 mrpack |
| `ymcl_pack_delta_publish` | 使用 delta 和 uploadIds 发布增量 |
| `ymcl_pack_download` | 按 offset/length 下载 mrpack，返回整包摘要 |

发布管理工具需要 `plugin:ymcl-adapter:publish`，下载工具需要 `plugin:ymcl-adapter:view` 并遵守测试服下载范围。MCP 工具只声明 MCP 触发器，写操作逐次校验宿主授权。网页和 MCP 复用发布控制器；版本不可覆盖。发布后清理失败返回 `cleanupPending`，发布结果仍成功，可调用 abort 重试清理。

## 整包发布

1. 本地生成脱敏 mrpack。仅收集计划分发的 mods、指定配置与资源；禁止复制整个测试实例。账号、游戏会话、启动参数、日志、地图缓存、历史地址不入包。
2. `ymcl_upload_begin({filename,totalBytes,sha256})`，按返回的 `chunkBytes` 上传。每片固定 196608 字节，末片可短；重复片必须字节一致。每用户最多 4 个、全站 32 个并发暂存，24 小时过期；单文件上限 256 MiB。
3. `ymcl_pack_publish({packId,version,uploadId,channel,notes,testOnly,bind})`。测试客户端设 `testOnly:true`；可传 `bind:{serverId,updatePolicy:"prompt"}` 同时投放。
4. 检查版本、清单、下载摘要，再用有权限的启动器账号验证导入。

## 增量更新

上传所有 changed 文件，再上传所有 added 文件；`uploadIds` 严格对应这两个数组的拼接顺序。支持删除、移动以及 policy/feature，复用 MIP delta 结构：

```json
{
  "packId": "example-test",
  "delta": {
    "baseVersion": "1.0.0",
    "version": "1.0.1",
    "channel": "test",
    "testOnly": true,
    "changed": [{"path": "config/example.properties"}],
    "added": [],
    "deleted": ["mods/old.jar"],
    "moved": []
  },
  "uploadIds": ["<上传返回的 id>"]
}
```

成功后保留新版本完整 mrpack，首次安装可直接取得最新状态；已有客户端按 manifest 更新。若服务器绑定使用 pinnedVersion，应随发布显式更新绑定；不固定版本时按渠道选择最新版。

## 测试服权限

Minecraft 服务器编辑页启用“测试服”；旧数据默认公开。用户可见性和发布管理权限分别校验：

| 主体 | 测试服/版本列表 | manifest/mrpack/CAS 下载 |
| --- | --- | --- |
| 匿名、普通账号、仅 manage/publish | 隐藏 | 拒绝 |
| `plugin:minecraft-server:test:view` | 可见 | 拒绝 |
| 再具备 `plugin:minecraft-server:test:download` | 可见 | 允许 |

下载须同时有 view/download。管理面仍使用其独立权限；管理权限本身不扩大玩家数据范围。测试包不能绑定公开服，与公开服须用独立 packId。测试绑定的访问标记持久化，解绑不自动公开。赛季绑定也参与检查，包括停用服务器。公开目录不导出测试服；列表先过滤再计数/分页；SSE 实时与重放均过滤。

CAS 按实际版本引用授权；同摘要确实有公开版本/公开镜像引用时可以公开，孤立暂存对象拒绝下载。测试包使用本地鉴权网关并跳过 PDS 入库与重定向，响应 `private, no-store`。

现有启动器的增量并发下载不携带域会话，因此私有 manifest 为本站网关签发 15 分钟、单版本摘要范围的随机下载票据。插件重载、版本删除或过期使票据失效；角色权限撤销后，已签发票据最长仍可使用到过期。票据属于临时凭据，不记录进日志或分发包，不附加到第三方 URL。

## 直连与上传辅助工具

`tools/ymcl/mcp-client.py` 从本机 Codex 的现有 MCP 配置读取认证，禁用 HTTP 代理，可按域名连接指定内网地址，同时保留 TLS/SNI 校验：

```bash
python3 tools/ymcl/mcp-client.py --config-server yudream-mcpanel \
  --resolve www.example.com=192.168.1.10 list
python3 tools/ymcl/mcp-client.py --config-server yudream-mcpanel \
  --resolve www.example.com=192.168.1.10 upload /absolute/path/client.mrpack
```

上传输出 uploadId，网络中断后使用 `upload ... --resume <id>`。`call <tool>` 从 stdin 读取 JSON；`serve` 为 MCP stdio 透明桥接入口。配置和命令不包含密钥明文。大文件分片请求不自动重试，恢复前先查状态，避免把操作回执丢失误当作未发布。

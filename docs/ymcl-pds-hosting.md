# YMCL PDS 资源托管与 MR / CF 缓存代理

托管适用于 `ymcl-adapter` 0.14.0 起，MR / CF 代理从 0.15.0 起，后台配置页面从 0.16.0 起。服务端直接调用阿里云企业 PDS HTTP API，不需要在宿主安装阿里云 CLI。

## 下载流程

```mermaid
sequenceDiagram
    participant Admin as 管理员
    participant Adapter as YMCL 适配器
    participant PDS as 企业 PDS
    participant Launcher as 启动器
    Admin->>Adapter: 上传 mrpack / 增量 / 主动镜像
    Adapter-->>Admin: 发布结果 + pds 排队结果
    Adapter->>Adapter: 后台取资源，校验 SHA512 与大小
    Adapter->>PDS: SHA1 去重、分片上传、完成、核验元数据
    Launcher->>Adapter: GET /mip/objects/{sha512}
    Adapter->>PDS: 取得短效下载 URL（内存缓存）
    Adapter-->>Launcher: 302 Location，Cache-Control: no-store
    Launcher->>PDS: GET / Range 下载
```

- mrpack 的外部资源引用和 overrides、增量二进制、主动镜像共用 SHA512 对象，移动路径或重复发布不重传。
- 新整包在发布时将 `modrinth.index.json` 的 `downloads` 首项改为插件下载入口，原始来源保留在后。文件摘要、env、依赖和其它 ZIP 成员不变；原始上传另存 `packs/originals/`。
- 发布后留存的分发归档保持不变，整包目录中的 SHA512 与实际下载字节一致。已有版本归档不会被改写；可以补同步已有版本资源，用于后续增量清单分发。已有版本的首装归档需发布新版本才能改写下载地址。
- 增量清单在镜像就绪后优先加入插件 HTTP 来源，并保留原来源。动态合成的首装包同样使用已就绪镜像；未同步的 CAS 内容仍嵌入 overrides。
- PDS 控制面不可用时，下载入口回退本地 CAS 或登记的原始 HTTPS 来源。PDS 数据面下载失败后，启动器可继续尝试清单中其它来源。
- HEAD 由插件返回大小和摘要；不会把 HEAD 重定向到 GET 签名链接。本地 CAS 回退支持单段 Range；PDS 的 Range 请求由客户端跟随 302 后直接发送。
- 下载入口保持原 MIP 公共分发语义。此功能不改变现有下载令牌、BMCLAPI 镜像链或网关统计；302 不表示下载已完成。

## 后台配置（0.16.0 起）

安装并启用插件后，打开「YMCL 适配器 → PDS 配置」。此页面需要 `plugin:ymcl-adapter:publish` 权限。

1. 在「资源托管」填写企业代码、空间 ID、父目录 ID、托管目录名称与本站公开 HTTPS 地址，输入 PDS API Key 并打开托管开关。父目录默认 `root`，目录名称默认 `ymcl`。Key 应具备目标空间的读取、创建和上传权限。
2. 在「MR / CF 代理」设置代理开关、鉴权方式、队列上限，并填写 CF API Key；MR 公共元数据无需 Key。
3. 需要时在「抓取限制」调整单文件大小上限（默认 1GiB，最高 8GiB）和额外允许下载的完整域名。默认已允许 Modrinth CDN、ForgeCDN 与 GitHub 常用资源域名。
4. 点击页面顶部「保存配置」。新配置立即应用到整合包上传、对象下载、资源代理及其后台工作线程，无需重载插件或重启宿主。未完成队列与已就绪缓存索引保留。

PDS Key 与 CF Key 随配置一起存入宿主插件加密凭据存储，不进入普通文档集合。GET 配置只返回是否已配置密钥；密码框留空保存会保留旧值。清除必须勾选相应开关；清除 PDS Key 时还须关闭托管。保存失败时，原运行配置与持久配置保持不变。插件重载后从已保存配置恢复。

本站公开地址须为启动器可访问的 HTTPS 地址，可包含部署前缀；它用于生成整包内的稳定资源入口。新整包中的资源入口会被固定保存，应保持该地址可用。

切换企业、空间、父目录或目录名称会使用新的镜像队列，避免复用其它目标空间的 fileId；原远端文件和原目标的索引仍会保留。仅轮换密钥不会改变内容目标。对象名称采用完整 SHA512，同名不同内容会同步失败，插件不会删除远端文件。

「MR / CF 代理」分区会显示可复制的代理基址，页面顶部可前往「下载分发」设置来源链。具体见下方「启动器下载分发」。

外部抓取只允许 HTTPS/443，逐跳检查域名白名单和公网 DNS 地址，限制重定向次数、下载字节数和超时。自定义域名及其重定向目标需分别加入白名单。

宿主需能连接官方 API 与 CDN。需要 HTTPS 出站代理时，可在启动宿主 JVM 时设置 `-Dhttps.proxyHost=<代理地址> -Dhttps.proxyPort=<端口>`，并按部署网络设置 `http.nonProxyHosts`；参数参见 [JDK 21 网络配置](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/net/doc-files/net-properties.html)。

## 缓存管理（0.17.0 起）

打开「YMCL 适配器 → PDS 缓存」，或在 PDS 配置页点击「查看缓存」。页面与配置共用 `plugin:ymcl-adapter:publish` 权限。

- 0.17.1 起与「系统用户」采用相同的框架表格页布局：统计、检索和表格独立成块，统计可折叠并记忆状态，表格内部滚动且分页固定在底部。默认显示「缓存文件」；「MR / CF 资源」仅列经过资源代理登记的下载，不包含只经整合包上传登记的文件。
- 展开「搜索」后填写条件，点击「筛选」提交，或点击「重置」恢复全部记录；编辑中的条件不会提前触发请求。行操作统一位于操作菜单，列显隐、自动刷新开关及配置入口位于表格工具区。
- 总览展示当前目标的去重缓存文件数、已就绪文件合计大小、资源队列和文件队列，两个队列分别统计，不能相加作为唯一文件数。
- 「MR / CF 资源」按来源、资源类型、状态和名称/文件名/项目/SHA512 筛选；「缓存文件」展示共用内容索引，可按状态与 SHA512 搜索。均为服务端分页。
- 查看失败原因、尝试次数和下次自动重试时间；失败及受阻记录可手动重试。资源队列满、功能暂停或任务已被其他请求处理时，服务端拒绝重试并保留错误反馈。
- 默认每 10 秒刷新，可关闭；页面隐藏、查看详情或正在重试时暂停自动刷新，离开页面释放定时器。托管暂停后仍能查看当前目标的原缓存及队列。
- 下载请求、PDS 命中、回源请求和命中率从 0.17.0 启用后开始累计，只统计有效 GET 响应；HEAD、鉴权失败和无效资源不计。回源包括官方跳转与本地文件返回，302 不代表玩家下载完成。
- 请求计数按目标隔离，保存在 `ymcl_pds_requests`；配置热更新共用计数器，每 10 秒落盘、插件停用时落盘。进程异常退出可能丢失最近一个落盘周期的计数。
- 实际 PDS 下载流量没有接入日志或监控，页面明确显示未接入，不能用缓存容量或文件大小推算下载流量。企业总下行流量在 PDS 控制台查看。

## 管理接口

以下均需 `plugin:ymcl-adapter:publish` 权限，实际前缀为 `/api/plugins/ymcl-adapter`；响应使用宿主管理 API 信封。

| 方法 | 插件相对路径 | 作用 |
| --- | --- | --- |
| GET | `/v1/admin/pds/summary` | 当前目标的缓存数、容量、队列及请求计数；实际流量未接入 |
| GET | `/v1/admin/pds/config` | 读取后台配置、启用状态与密钥配置标记；不返回 Key |
| PUT | `/v1/admin/pds/config` | 保存配置并立即应用；空密钥保留旧值，`clearApiKey` / `proxy.clearCurseforgeApiKey` 显式清除 |
| GET | `/v1/admin/pds/objects?page=1&size=20&status=failed&q=sha512片段` | 分页查看 `pending/syncing/ready/failed`，省略 status 查看全部 |
| POST | `/v1/admin/pds/sync` | `{"packId":"demo","version":"1.0.0"}` 为已有版本登记资源同步 |
| POST | `/v1/admin/pds/objects/{sha512}/retry` | 重试一个对象，重新校验本地内容或原始来源 |

上传响应新增 `pds` 字段，例如 `{"enabled":true,"queued":12}`。这是后台任务登记结果；同步完成情况以对象状态为准。发布已成功但登记异常时返回 `pds.error=enqueue_failed`，可对该版本调用补同步接口。

任务记录保存在 `ymcl_pds_objects`，签名链接只在内存缓存。默认单线程，每轮最多处理 8 个对象，每个失败对象最多自动尝试 5 次并退避；达到上限后由管理员重试。插件停用会取消工作线程，重启后继续未完成任务。

## MR / CF 自动缓存代理（0.15.0 起）

代理覆盖 Modrinth、CurseForge 的实际资源文件，包括模组、整合包、材质包等。无需先上传 mrpack，也无需预先登记文件。项目搜索、介绍、图片和其它 API 请求继续使用下载分发中配置的原来源。

1. 启动器将官方文件 URL 的路径映射到插件代理基址。
2. 首次 GET 返回 `302` 到官方 CDN，同时持久化缓存任务；请求线程不等待上游下载或 PDS 上传。
3. 后台查询官方 API，校验项目、文件身份、大小和散列。MR 使用官方 SHA512；CF 使用官方 SHA1，并计算 SHA512 进入共用内容索引。
4. 校验通过后上传 PDS，状态变为 `ready`。后续 GET 返回 PDS 短效签名 URL；PDS 控制面异常时回退官方 CDN。
5. HEAD 不触发新任务；已有元数据时由插件返回大小，缓存命中时不会向 GET 签名地址发 HEAD。Range 由客户端在跟随 302 后直接请求 PDS。

首次请求触发后台下载，缓存完成前仍使用官方源；这段时间内的重复请求合并为一个填充任务。默认缓存队列上限 256，单线程每轮最多处理 8 个资源，与整合包队列共享上传锁。失败退避重试最多 5 次；插件重启后恢复队列。队列已满时直接回退官方源。

### 目录与索引

新资源首次写入时位于：

```text
{PARENT_FILE_ID}/{FOLDER_NAME}/resources/{modrinth|curseforge}/{type}/{projectId}/{versionId}/{sha512}
```

`type` 包括 `mod/modpack/resourcepack/shader/datapack/world/other`。目录和文件身份取官方元数据；MR 的旧版版本号路径会解析成稳定 version ID。项目名称、原文件名、类别标签、游戏版本、加载器、校验值和缓存状态保存在 `ymcl_pds_resources`，用于管理员筛选。未知分类进入 `other`。

同一 SHA512 与 mrpack 引用、overrides、增量共用 `ymcl_pds_objects`。若内容已经存入其它分类或旧目录，直接复用该对象，保留新的资源分类索引。不会为了分类移动或复制已有远端文件。

### 代理配置

在「PDS 配置 → MR / CF 代理」设置：

| 页面字段 | 默认 | 用途 |
| --- | --- | --- |
| 启用资源代理 | 开启 | 仍要求同时启用 PDS 托管 |
| 下载鉴权 | 下载令牌 | `token` 使用现有 `dlt1.*` 下载令牌；公开下载对应 `public` |
| 缓存队列上限 | `256` | 等待、处理及待重试任务上限，范围 1..4096 |
| CurseForge API Key | 未配置 | 服务端专用 CF API Key，只发往官方 CF API |

MR 公共元数据无需 Key。CF 未配置 Key 时，任务记录为 `blocked/resource_curseforge_key_missing`，下载回退官方 CDN；在后台补齐 Key 并保存后，可通过管理员接口重试这些资源。CF 明确禁止第三方分发、文件不可用、下载地址缺失时不缓存。只有官方 API 确认该文件可分发且提供匹配下载地址后，才在 ForgeCDN 的 mediafilez 节点与 API 返回的节点之间回退。普通下载回退使用同一文件的官方 CDN 路径，CF 默认 mediafilez，文件目录余数不补零。

代理只接受下列固定文件路径，不提供任意 URL 代理。元数据里的下载地址也必须与请求的官方文件身份匹配。下载令牌、宿主认证头、PDS Key 与 CF Key 不会进入外部资源请求、跳转 URL 或资源索引。

| 方法 | 插件相对路径 | 作用 |
| --- | --- | --- |
| GET / HEAD | `/v1/proxy/data/{projectId}/versions/{versionIdOrNumber}/{filename}` | MR 资源，兼容两种 Modrinth CDN 主机 |
| GET / HEAD | `/v1/proxy/files/{prefix}/{suffix}/{filename}` | CF 资源，兼容 edge/mediafilez/media ForgeCDN 的文件路径 |
| GET | `/v1/admin/pds/resources?page=1&size=20&provider=modrinth&type=mod&status=ready&q=名称` | 分类分页，所有筛选项均可省略 |
| POST | `/v1/admin/pds/resources/{id}/retry` | 清除失败次数并重新取得官方元数据 |

管理接口仍需 `plugin:ymcl-adapter:publish`；资源 `id` 从分页结果读取。状态为 `pending/resolving/syncing/ready/failed/blocked`。`/v1/admin/pds/config` 保留原有存储字段，并增加 `proxy` 配置摘要，不返回 CF Key。

资源响应包含 `X-YMCL-Cache`：`pending/resolving/syncing` 表示正在填充，`hit` 表示 PDS 命中，`failed/blocked/busy` 表示本次使用官方源。302 始终带 `Cache-Control: no-store` 与 `Referrer-Policy: no-referrer`。302 本身不计作已完成的下载字节。

### 启动器下载分发

在现有「下载分发」页面，将网关及 gateway 来源的基址设为：

```text
https://<你的宿主公开域名>/api/plugins/ymcl-adapter/v1/proxy
```

认证方式选择「下载令牌」，与 PDS 配置中的下载鉴权一致。若选择公开下载，则下载分发的网关认证选择「匿名」。MR / CF 类别顺序设为 `gateway → official`，或将 gateway 放入已有源链。只为 MR / CF 类别使用这个资源代理基址；原版 Minecraft、加载器等类别继续使用原有网关或其它来源。插件不会自动覆盖管理员已保存的下载分发配置。

启动器需要包含通用网关的 MR / CF 文件路由适配：保留上面的完整路径前缀，文件请求追加 `?key=<下载令牌>`，API 请求仍按链访问其它来源。旧启动器未映射这些文件路径时，配置 gateway 本身不会启用资源缓存。

官方契约参考：[MR 文件校验元数据](https://docs.modrinth.com/api/operations/getversion/)、[MR 版本号或 ID 查询](https://docs.modrinth.com/api/operations/getversionfromidornumber/)、[MR 项目类型与分类](https://docs.modrinth.com/api/operations/getproject/)、[CF Files API 与 SHA1](https://docs.curseforge.com/rest-api/)。

## 旧版环境配置兼容与测试

0.14 / 0.15 版本使用以下环境配置。0.16 起，仅在尚未通过后台保存过配置时读取这些变量作为初始值；保存后以加密配置为准，即使关闭托管或清除密钥也不会重新读取旧环境值。新部署直接使用后台页面即可。显式真实上传测试仍可用以下变量注入测试进程。API Key 不放前端、版本清单或插件文档库。下面的 Key 是占位符。

```dotenv
YUDREAM_YMCL_PDS_DOMAIN_ID=your-domain
YUDREAM_YMCL_PDS_DRIVE_ID=2
YUDREAM_YMCL_PDS_PARENT_FILE_ID=root
YUDREAM_YMCL_PDS_FOLDER_NAME=ymcl
YUDREAM_YMCL_PDS_API_KEY=<通过服务端密钥管理器注入>
YUDREAM_YMCL_PDS_PUBLIC_ORIGIN=https://admin.example.com
```

`DOMAIN_ID`、`DRIVE_ID`、`API_KEY` 三项齐全才启用；未配置时沿用本地 CAS 和原站。Key 应具备目标空间的读取、创建和上传权限。Key 轮换后重载插件，域、空间或父目录切换会形成新的镜像队列，避免复用其它空间的 fileId。

`PARENT_FILE_ID` 默认为 `root`；插件在该目录下创建或复用 `FOLDER_NAME`，默认 `ymcl`。对象名是完整 SHA512，不会按用户路径覆盖现有文件；同名但内容不同会同步失败。同名未完成上传保留失败状态，可从管理员接口重试；插件不删除远端文件。

`PUBLIC_ORIGIN` 建议明确设置为启动器可访问的站点公开 HTTPS 地址；可含宿主部署前缀。未设置时使用上传请求的 origin，反向代理应正确传递 `X-Forwarded-Proto/Host`。新整包中的资源入口会被固定保存，应保持该地址可用。

MR / CF 测试另支持 `YUDREAM_YMCL_PROXY_ENABLED`、`YUDREAM_YMCL_PROXY_AUTH`、`YUDREAM_YMCL_PROXY_MAX_PENDING` 与 `YUDREAM_YMCL_CURSEFORGE_API_KEY`。旧环境配置的额外来源变量为 `YUDREAM_YMCL_PDS_SOURCE_HOSTS`，单文件上限变量为 `YUDREAM_YMCL_PDS_MAX_OBJECT_BYTES`。

## 验证

常规验证：

```sh
mvn -pl yudream-plugins/yudream-plugin-ymcl-adapter -am test -Djava.awt.headless=true
mvn -pl yudream-plugins/yudream-plugin-ymcl-adapter -am package -DskipTests
```

`YmclPdsLiveSmokeTest` 默认跳过。仅在明确需要真实写入测试时设置 `YUDREAM_YMCL_PDS_LIVE_TEST=true`，并注入上述凭据；测试在指定目录上传一个微型固定内容对象，验证同名复用、签名 GET、Range 206 和完整 SHA512，不删除文件。

`YmclResourceProxyLiveSmokeTest` 也默认跳过。设置 `YUDREAM_YMCL_PROXY_LIVE_TEST=true` 与 `YUDREAM_YMCL_PROXY_TEST_PATH=/v1/proxy/data/<项目>/versions/<版本>/<文件>`，或 CF 的 `/v1/proxy/files/<前缀>/<余数>/<文件>`，对指定的一个不超过 256KiB 的公开文件验证：冷请求回退下载、官方元数据、SHA1 / SHA512 校验、分类上传、再次命中 302、HEAD 200 与 Range 206。CF 测试还需注入服务端 CF Key。此测试会写入该资源及必要分类目录。

官方接口参考：[企业 API Key](https://help.aliyun.com/zh/pds/drive-and-photo-service-ent/user-guide/create-and-use-api-keys)、[创建文件](https://help.aliyun.com/zh/pds/drive-and-photo-service-dev/developer-reference/api-pds-2022-03-01-createfile)、[完成上传](https://help.aliyun.com/zh/pds/drive-and-photo-service-dev/developer-reference/api-pds-2022-03-01-completefile)。

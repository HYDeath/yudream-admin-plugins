# 游戏助手

独立插件 `game-assistant`，将 Steam 查价、小黑盒游戏详情和 Epic 免费游戏整合为同一查询入口，并可由 `ai-chatbot` 调用。当前版本为 `1.0.1`，聊天接入版本为 `1.13.0`。

## 查询能力

| 查询 | 内容 | 来源 |
| --- | --- | --- |
| Steam 价格 | 当前售价、原价、折扣、与已记录最低价的差额 | Steam 商店、小黑盒 |
| 促销历史 | 近 720 天最低记录、最近 5 次促销区间 | 小黑盒 |
| 全球区价 | 按小黑盒人民币折算价格排列，最多 10 个地区 | 小黑盒 |
| 游戏资料 | 发售日期、开发商、发行商、简介、Steam 在线人数 | Steam |
| 小黑盒详情 | 游戏详情页面截图；支持 Steam 和小黑盒 PC 游戏分享链接、QQ 分享卡片 | 小黑盒、宿主渲染服务 |
| Epic 免费游戏 | 当前限免、下期预告、领取起止时间与官方商店链接 | Epic Games Store |

支持游戏名称、Steam AppID 和可信游戏详情链接。同名结果有歧义时返回候选 AppID，再用 AppID 查询。价格与 AppID 均保持字符串；金额计算使用十进制。

## 群聊命令

```text
/steamprice 艾尔登法环
/steam查价 1245620
/steamprice history 1245620
/steamprice regions 1245620
/steamprice info -US 1245620
/小黑盒 1245620
/epic
/epic US
```

名称包含空格时可直接在命令后输入。地区可使用 CN、US、JP 等代码及常见中文地区名；省略时使用管理员配置。`/小黑盒` 先回复游戏资料，再尝试发送详情截图；截图失败时保留文字与详情链接。Epic 手动查询同时尝试生成卡片，渲染失败保留文字。

## 聊天工具

安装并启用游戏助手后，聊天插件可调用两个公开只读工具：

- `game_assistant.steam_query`：参数 `game`，可选 `mode`（summary/history/regions/info）、`country`。
- `game_assistant.epic_free_games`：可选 `country`、`includeUpcoming`。

例如“艾尔登法环现在多少钱”“Epic 本周送什么游戏”。是否调用仍取决于聊天群策略、当前触发类型是否开放工具，以及模型判断。访客工具名单只增加这两个具名工具，不授予宿主工具通配访问。游戏助手未安装或未启用时，不向模型暴露这两个工具。

工具只返回查询数据，不登录游戏账号、不代为购买或领取。账号扫码登录、小黑盒帖子图文与视频解析未包含在首版。

## 后台与权限

菜单位于“娱乐”分类下的“游戏助手”：

- **游戏查询**：切换 Steam / 小黑盒和 Epic、地区与查询类型，查看结果或请求小黑盒截图。需要 `plugin:game-assistant:view`。
- **助手设置**：全局暂停 Steam/Epic 查询，修改默认地区；从真实机器人连接和群聊列表选择目标，再保存该群的链接预览、Epic 推送开关。需要 `plugin:game-assistant:config`。

群链接预览、Epic 更新推送默认关闭。自动预览同群间隔至少 15 秒，并对消息去重。Epic 约每 5 分钟检查一次；开启后首次发现当前免费游戏会发送，之后只在免费批次变化时发送。成功投递按群记录，失败在下一次检查重试；宿主中途重启、发送超时等无法确认结果的情况可能重复投递。机器人连接需具备主动向该群发送消息的能力。

设置使用宿主插件文档存储，不需要新增数据库表或配置外部 API Key。禁用插件会释放监听、定时检查和查询线程。

## 数据与运行条件

- 当前价来自 Steam；历史来源失败时不会把历史价格当成当前售价。
- 只有上游明确给出最低记录时才称“小黑盒记录史低”；从时间窗口计算的最低值会标“近 720 天记录最低”。促销区间由历史价格点推导，不能作为精确截止时间。
- 查询结果最多缓存 2 分钟并保留实际查询时间；Epic 缓存遇到已知促销起止边界立即失效。
- 外部接口可能返回空数据或受网络、地区限制。小黑盒没有可用历史或区价时，展示缺失说明，保留可用的 Steam 结果。价格、地区购买资格与领取结果以商店为准。
- 小黑盒截图及 Epic 图片卡片需要宿主渲染服务可用。小黑盒为动态页面，渲染服务的 URL 截图必须启用 JavaScript、加载公开样式/图片并等待正文；旧的禁用脚本、拦截子资源模式会得到白屏，升级插件时需同时更新渲染服务。插件会拒绝空白或损坏截图，保留文字与详情链接。详情页登录要求、反爬或页面变更仍可能导致截图失败或显示登录页。
- 外网请求固定 HTTPS 数据源、有超时和响应大小限制；游戏详情截图地址由已校验 AppID 构造。

## 参考项目

- [astrbot_plugin_steam_price_heybox](https://github.com/penguin-madagascar/astrbot_plugin_steam_price_heybox)
- [astrbot_plugin_steaminfo_xiaoheihe](https://github.com/xiaoruange39/astrbot_plugin_steaminfo_xiaoheihe)
- [astrbot_plugin_epic_freegame](https://github.com/xiaoruange39/astrbot_plugin_epic_freegame)

采用 YuDream 已发布 SPI 与前端组件重新实现。三个上游的固定提交、版权与 MIT 许可保留在插件 JAR 的 `META-INF/NOTICE.txt` 和 `META-INF/licenses/`。

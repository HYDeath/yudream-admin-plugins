# QQ 官方机器人联动盘点

生成时间：2026-11-09。此清单来自当前源码中的 `@PluginCommand` 与消息交互注册，不包含任何凭证。

## 当前已接入官方消息入口

- `qqrobot`：统一接收官方 QQ `C2C_MESSAGE_CREATE` / `GROUP_AT_MESSAGE_CREATE`，支持无 `/` 前缀的绑定、解绑、背包、末影箱、潜影盒、在线、玩家查询、注册审核。
- `qq-binding`：通过宿主消息身份（官方 QQ 使用 user_openid/member_openid）完成绑定。
- `qqbot-automation`：接收入群申请并调用官方 `set_group_add_request` 审批接口；普通成员申请不会触发机器人入群欢迎语。
- `minecraft-server`：通过服务端桥接为在线列表、玩家信息和模板变量提供数据。

## 已注册消息事件联动

| 插件 | 事件 | 作用 | 官方 QQ 状态 |
| --- | --- | --- | --- |
| `qqrobot` | `message_receive`、`friend_add`、`group_request` | 官方 QQ 指令、好友欢迎语、机器人入群提示 | 已接入 |
| `qqbot-automation` | `group_request`、`message_receive` | 入群审核、风控与媒体任务 | 已接入宿主事件 |
| `ai-chatbot` | `message_receive` | 群聊 AI 对话与图片画像 | 已接收事件，命令需通用桥 |
| `questionbank` | `message_receive` | 题库消息交互 | 已接收事件，需按功能开关确认 |
| `web-card` | `message_receive` | 网页卡片/图片回复 | 已接收事件，需按功能开关确认 |
| `minecraft-server` | `message_receive` | 服务端查询与在线数据 | 已由 QQ 模板/快捷词专项处理 |

## 已声明命令与通用命令桥

| 插件 | 命令数 | 适合 QQ | 当前状态 |
| --- | ---: | --- | --- |
| `ai-chatbot` | 2 | 高 | 已可转发；需要站点权限的命令按绑定账号校验 |
| `mcguess` | 25 | 高 | 已可转发；匿名小游戏命令可直接使用 |
| `minecraft-activity-proof` | 2 | 高 | 已可转发；需要绑定/权限的命令按站点账号校验 |
| `minecraft-server` | 2 | 高 | 已由 QQ 入口专项处理 |
| `pony` | 8 | 高 | 已可转发；匿名玩法命令可直接使用 |
| `project-progress` | 4 | 高 | 已可转发；需要绑定/权限的命令按站点账号校验 |
| `qq-binding` | 2 | 需评估 | 已由 QQ 入口专项处理 |
| `wallet` | 2 | 高 | 已可转发；需要绑定账号的命令按站点账号校验 |
| `wordle` | 8 | 高 | 已可转发；匿名玩法命令可直接使用 |
| `yudream-skin` | 1 | 高 | 已可转发；需要绑定账号的命令按站点账号校验 |

## 联动建议

1. 保持 QQ 官方机器人作为唯一消息宿主，所有出站统一使用宿主 `PluginMessagingService`，插件不再自建 QQ Webhook。
2. 宿主命令服务现在提供 `publish` 端口，QQ 自有快捷词未命中时会按命令名转发到已注册 `@PluginCommand`；这样 AI、钱包、任务、小游戏、皮肤等插件复用现有处理器。
3. 对需要图片的插件统一调用 `message-render` 能力；模板中的资源包、皮肤、PAPI 数据只允许由后端白名单注入。


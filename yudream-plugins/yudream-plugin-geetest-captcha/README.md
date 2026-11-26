# 人机验证插件（geetest-captcha）

注册流程接入极验 4.0（GeeTest v4）的人机校验。**本插件不存放任何密钥**：
`captchaId` 由后台配置页保存，`captchaKey` 只进宿主加密存储（`PluginSecretStore`）
或环境变量 `YUDREAM_GEETEST_CAPTCHA_KEY`，源码与仓库内没有真实凭据。

## 接入链路

```
前端 initGeetest4 → 拿到 lot_number 等四参
   → POST /api/platform/plugins/geetest-captcha/public/verify
   → 服务端算 sign_token（HMAC-SHA256，key=captchaKey, msg=lot_number）并请求极验 /validate
   → 通过则签发「按 username+email 绑定」的一次性票据（TTL 由配置决定）
   → 用户提交宿主 POST /api/user/register
   → RegisterInterceptor 在创建账号前原子核销票据（缺失/过期/已用一律拒绝）
```

宿主 `RegisterAttempt` 的 `attributes` 恒为空 Map，票据无法随请求携带，
所以只能按 `subjectKey = SHA-256(username + "\0" + email)` 反查——前端完成验证时
必须填与注册一致的用户名和邮箱。

## 一次消费的保证

票据文档 `id = subjectKey`，`consumed` 为整数。核销走宿主
`PluginDocumentStore.updateIfFieldAtMost(collection, id, "consumed", 0, doc)`，
即 MongoDB `findAndModify(query consumed<=0, set consumed=1)`，并发注册只有一个能成功。
**不要改成先读后写**，那会破坏这条保证。

## 三种模式

| 模式 | 触发条件 | 行为 |
|---|---|---|
| 在线 | `enabled` + `captchaId` + 私钥齐备 | 服务端二次校验 |
| 降级 | 在线模式下极验超时/非 200/响应异常 | 按官方建议放行，签 `degraded` 票据并记审计 |
| 离线 | `offlineEnabled` 且在线不可用，或管理员强制 | 本地 proof-of-work 挑战 + 一次性票据 |
| 关闭 | `enabled=false` | 完全放行，注册不受影响 |

降级（fail-open）是极验官方示例的语义：服务不可用时不阻塞业务。
普通用户的「没过验证」是 `fail`，仍然拒绝，两者在 `GeetestVerdict` 里分开。

## 端点

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/public/config` | 匿名 | 模式、captchaId、是否被封 |
| POST | `/public/challenge` | 匿名 | 离线挑战签发 |
| POST | `/public/verify` | 匿名 | 在线二次校验 / 离线挑战核销 → 票据 |
| GET | `/admin/settings` | `plugin:geetest-captcha:manage` | 配置读取（不含密钥） |
| PUT | `/admin/settings` | 同上 | 保存配置；`captchaKey` 空串=清除，缺省=不改 |
| GET | `/admin/audit` | 同上 | 失败审计分页 |

## 配置项

`enabled`、`captchaId`、`captchaKey`（只写）、`offlineEnabled`、`riskControlEnabled`、
`maxFailures`、`banMinutes`、`failureWindowMinutes`、`whitelistIps`、`whitelistUuids`、
`validateTimeoutMs`、`validateRetry`、`validateEndpoint`、`ticketTtlSeconds`。

## 离线模式怎么验

1. 后台把人机验证打开、**不填 captchaId / 私钥**，勾上「离线降级」；
2. 打开注册页，插件面板会显示「本地验证」并要用户名；
3. 点「开始本地验证」，浏览器算 proof-of-work（难度 3~6 个前导 0），成功后提示已验证；
4. 提交注册应成功；用同名账号再提交一次应被拒（票据已核销）。

也可以直接跑 `GeetestCaptchaControllerTest#offlineModeChallengeFlowWorks` 覆盖同一条路径。

## 扩展位

`GeetestIdentityProvider` 已经实现 `IdentityVerificationProvider`，注册页据此挂载面板。
找回密码等其它入口**未接入**：新增入口时复用 `GeetestTicketService` + `GeetestRegisterGuard`
的模式即可，不要复制校验逻辑。

# registration-provision

注册审核通过后，把官网主号/小号落地为 YGLogin 共享登录库中的游戏档案（`user_profiles`），并维护官网映射表
`website_primary_profiles` / `website_alt_profiles`。同时承担游戏密码修改、皮肤库登录开关（`skinId`）与正版改名同步。

## 共享登录库连接

配置文件：`/app/config/yglogin-provision.properties`（可用系统属性 `yglogin.provision.config` 覆盖），键为 `url`、`user`、`password`。
文件不存在时插件按“未接入 YGLogin 建档库”处理。

## 官网账号所需权限（生产必须）

官网账号只做列级授权，不给整表 UPDATE、不给 DELETE。把 `<yglogin_db>`、`<website_user>` 换成实际库名与账号：

```sql
GRANT SELECT, INSERT, UPDATE (`hashedPassword`, `premiumId`, `lastNickname`, `skinId`)
    ON `<yglogin_db>`.`user_profiles` TO `<website_user>`@`%`;
GRANT SELECT, INSERT, UPDATE (`player_name`)
    ON `<yglogin_db>`.`website_primary_profiles` TO `<website_user>`@`%`;
GRANT SELECT, INSERT, UPDATE (`player_name`)
    ON `<yglogin_db>`.`website_alt_profiles` TO `<website_user>`@`%`;
```

GRANT 只会追加权限，已有的 `hashedPassword`、`skinId` 列权限不受影响。`skinId` 列由 YGLogin 1.3.4 建表；旧库没有该列时，
先升级 YGLogin，或去掉语句中的 `` `skinId` `` 再执行。

| 权限 | 用途 | 缺失时的表现 |
|---|---|---|
| `user_profiles` SELECT, INSERT | 开通主号/小号、读取角色 | 开通失败 |
| `user_profiles` UPDATE(`hashedPassword`) | 官网修改游戏密码 | 密码修改失败 |
| `user_profiles` UPDATE(`skinId`) | 皮肤库登录开关 | 开关失败 |
| `user_profiles` UPDATE(`premiumId`, `lastNickname`) | 正版绑定写 premiumId、正版改名同步角色名 | 正版绑定、Microsoft 登录、定时续签、YGLogin 改名回推整体报“游戏登录档案同步失败” |
| 映射表 UPDATE(`player_name`) | 正版改名同步映射名；同时满足 MySQL 8 对 `SELECT ... FOR UPDATE` 的锁读权限要求 | 同上（报错 1142 `SELECT with locking clause command denied`） |

MySQL 8.0.22 起，`SELECT ... FOR UPDATE` 除 SELECT 外还要求该表上至少有 UPDATE、DELETE 或 LOCK TABLES 之一，列级 UPDATE 即可满足。

## 自检

- 插件启用时会在后台探测上述权限；缺失时日志出现 `YGLogin 共享登录库缺少写权限`，并附带补授语句。
- 管理员接口：`GET /api/plugins/registration-provision/admin/db-privileges`，返回 `configured`、`missing`、`grants`。
- 探针只执行 `WHERE 1=0` 语句并回滚，不读写任何行。

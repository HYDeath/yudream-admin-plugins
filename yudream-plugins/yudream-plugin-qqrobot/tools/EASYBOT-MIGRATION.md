# EasyBot 历史绑定迁移

使用已停止写入的 SQLite 快照或 SQLite 备份。在持有快照的机器上执行以下命令即可得到来源统计。

```sh
python easybot_migrate.py EasyBot.db
```

工具读取玩家、社交账号及绑定关系。`sourceReady` 表示通过源数据检查的绑定数。每个 QQ 及其全部角色一起检查，超限、身份异常和源内冲突分别计数。`--limit` 默认是 2，可设置为目标服配置的上限。三种目标操作都使用同一快照和同一上限。

将官网测试环境转发到本机回环地址，在 `EASYBOT_ADMIN_TOKEN` 环境变量中提供有机器人管理权限的 Authorization 请求头值。先预演并备份目标数据库，再安排停写窗口执行导入。

```sh
python easybot_migrate.py EasyBot.db --site http://127.0.0.1:18080
python easybot_migrate.py EasyBot.db --site http://127.0.0.1:18080 --mode apply
python easybot_migrate.py EasyBot.db --site http://127.0.0.1:18080 --mode rollback
```

插件通过自身存储接口处理记录。导入时写入数字 QQ、游戏名和游戏 UUID，绑定时间记为导入时间。原始 IP、适配器配置、服务器令牌、群关系和审核状态不在迁移范围。官方 OpenID 仍需官网验证码关联。现有角色、撤销记录和账号上限在写入前核对；`conflict` 和 `overLimit` 需要人工处理。中断后使用同一命令重跑，`existing` 表示已存在。回滚只删除该批次仍匹配的绑定。批次标识来自源绑定内容。

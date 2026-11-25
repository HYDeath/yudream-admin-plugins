package online.yudream.plugin.qqrobot.application.service;

import java.util.Map;
import java.util.Set;
import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.base.plugin.spi.system.user.PluginUserService;

/** 官网与 QQ 复用当前登录账号；调用参数不能指定其他用户。 */
public final class MyGameAccountsAiTool implements PluginAiTool {
	private final MyGameAccountsService accounts;
	private final SettingsService settings;

	public MyGameAccountsAiTool(PluginUserService users, BindingService bindings, SettingsService settings) {
		this(new MyGameAccountsService(users, bindings), settings);
	}

	public MyGameAccountsAiTool(MyGameAccountsService accounts, SettingsService settings) {
		this.accounts = accounts;
		this.settings = settings;
	}

	@Override public PluginAiToolDescriptor descriptor() {
		return new PluginAiToolDescriptor("qqrobot.my_accounts", "我的游戏账号", "查询当前登录用户绑定的游戏账号，不接受其他用户标识",
				"plugin:qqrobot:view", PluginAiToolRisk.READ, false, Set.of("MENTION"), Map.of());
	}

	@Override public PluginAiToolResult execute(PluginAiExecutionContext execution, PluginAiToolCall call) {
		if (execution == null || execution.userId() == null) return new PluginAiToolResult("denied", "请先登录官网或绑定当前 QQ 消息身份", Map.of());
		if (execution.channelId() != null && !execution.channelId().isBlank()) {
			var group = settings.group(execution.channelId());
			if (!group.enabled() || !group.queryEnabled()) return new PluginAiToolResult("denied", "当前群未开启游戏查询", Map.of());
		}
		return new PluginAiToolResult("accounts", "已查询当前账号的游戏绑定", Map.of("accounts", accounts.list(execution.userId())));
	}
}

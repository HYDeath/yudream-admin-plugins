package online.yudream.plugin.qqrobot.application.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.spi.system.user.PluginUserService;

/** 仅查询可信登录主体拥有的消息身份所绑定的游戏账号。 */
public final class MyGameAccountsService {
	private final PluginUserService users;
	private final BindingService bindings;

	public MyGameAccountsService(PluginUserService users, BindingService bindings) {
		this.users = users;
		this.bindings = bindings;
	}

	/** currentUserId 必须来自 HTTP principal 或宿主 AI execution，不能使用请求参数。 */
	public List<Map<String, String>> list(Long currentUserId) {
		if (currentUserId == null) {
			throw new QqRobotException(401, "请先登录");
		}
		var accounts = new LinkedHashMap<String, Map<String, String>>();
		for (var role : bindings.ownRoles(currentUserId, List.of())) {
			accounts.put(role.name(), Map.of("player", role.name(), "serverId", ""));
		}
		for (var identity : users.listMessagingIdentities(currentUserId)) {
			for (var record : bindings.owned(identity.identity(), identity.protocol(),
					identity.connectionId(), identity.groupOpenid())) {
				accounts.put(record.playerName(), Map.of("player", record.playerName(), "serverId", record.serverId()));
			}
		}
		return List.copyOf(accounts.values());
	}
}

package online.yudream.plugin.qqrobot.interfaces.controller;

import java.util.Map;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.qqrobot.application.service.MyGameAccountsService;

public final class MyGameAccountsController {
	private final MyGameAccountsService accounts;

	public MyGameAccountsController(MyGameAccountsService accounts) {
		this.accounts = accounts;
	}

	@PluginHttpEndpoint(method = "GET", path = "/me/game-accounts", permission = "plugin:qqrobot:view")
	public PluginHttpResponse gameAccounts(PluginHttpRequest request) {
		if (request == null || request.principal() == null || request.principal().userId() == null) {
			return PluginHttpResponse.rawJson(401, Map.of("code", 401, "message", "请先登录"));
		}
		return PluginHttpResponse.ok(Map.of("accounts", accounts.list(request.principal().userId())));
	}
}

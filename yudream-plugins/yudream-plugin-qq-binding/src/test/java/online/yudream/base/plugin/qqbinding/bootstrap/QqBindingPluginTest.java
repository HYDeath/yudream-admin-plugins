package online.yudream.base.plugin.qqbinding.bootstrap;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.spi.annotation.PluginCommand;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QqBindingPluginTest {
	@Test
	void actualCommandAnnotationsRegisterOnlyProfileAndNeverGenericBinding() {
		var commands = Arrays.stream(QqBindingPlugin.class.getMethods())
				.map(method -> method.getAnnotation(PluginCommand.class))
				.filter(java.util.Objects::nonNull).toList();
		assertEquals(List.of("qq-binding.profile"), commands.stream().map(PluginCommand::code).toList());
		assertEquals(List.of("我的账号"), commands.stream().map(PluginCommand::command).toList());
		var context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[]{PluginContext.class}, (proxy, method, args) -> {
			throw new AssertionError("onEnable 不应另行动态注册绑定指令: " + method.getName());
		});
		new QqBindingPlugin().onEnable(context);
	}

	@Test
	void anonymousCannotIssueIdentityCode() {
		var plugin = new QqBindingPlugin();
		assertEquals(401, plugin.issueCode(null, null).status());
		assertEquals(401, plugin.issueCode(new PluginHttpRequest("POST", "/binding-codes", Map.of(), Map.of(), "", null), null).status());
		assertEquals(401, plugin.issueCode(new PluginHttpRequest("POST", "/binding-codes", Map.of(), Map.of(), "",
				new PluginPrincipal(null, List.of("*"))), null).status());
	}
}

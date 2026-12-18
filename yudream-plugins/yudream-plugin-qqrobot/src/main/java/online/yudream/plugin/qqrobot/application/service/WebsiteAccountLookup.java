package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.registrationprovision.api.WebsiteAccounts;
import online.yudream.base.plugin.spi.core.PluginContext;

/** 官网账号资格查询；单独成类，registration-provision 缺失或过旧时只影响本类。查不到一律抛异常。 */
public final class WebsiteAccountLookup {
    private final PluginContext context;

    public WebsiteAccountLookup(PluginContext context) {
        this.context = context;
    }

    public String standing(Long owner) {
        try {
            if (!context.dependencyAvailable("registration-provision")) throw QqRobotException.unavailable("官网账号服务暂不可用");
            return context.service("registration-provision", WebsiteAccounts.class)
                    .orElseThrow(() -> QqRobotException.unavailable("官网账号服务暂不可用")).account(owner.toString()).standing().name();
        } catch (LinkageError error) {
            throw QqRobotException.unavailable("官网账号服务版本过旧");
        }
    }
}

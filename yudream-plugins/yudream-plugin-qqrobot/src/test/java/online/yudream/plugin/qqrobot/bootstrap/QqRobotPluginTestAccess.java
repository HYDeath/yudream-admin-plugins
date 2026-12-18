package online.yudream.plugin.qqrobot.bootstrap;

import online.yudream.base.plugin.spi.system.user.PluginUserService;
import online.yudream.plugin.qqrobot.application.service.BindingService;
import online.yudream.plugin.qqrobot.application.service.QqLinkService;
import online.yudream.plugin.qqrobot.application.service.SettingsService;

/** 让其他包的测试用上插件真实的接线，而不是另写一份。 */
public final class QqRobotPluginTestAccess {
    private QqRobotPluginTestAccess() { }

    public static QqLinkService.Accounts accounts(PluginUserService users, BindingService bindings) {
        return QqRobotPlugin.linkAccounts(users, bindings);
    }

    public static QqLinkService.Groups groups(SettingsService settings) {
        return QqRobotPlugin.linkGroups(settings);
    }
}

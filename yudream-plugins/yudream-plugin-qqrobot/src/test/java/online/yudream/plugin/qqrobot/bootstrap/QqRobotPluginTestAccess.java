package online.yudream.plugin.qqrobot.bootstrap;

import online.yudream.base.plugin.spi.system.user.PluginUserService;
import online.yudream.plugin.qqrobot.application.service.QqLinkService;
import online.yudream.plugin.qqrobot.application.service.SettingsService;

/** 让其他包的测试用上插件真实的接线，而不是另写一份。 */
public final class QqRobotPluginTestAccess {
    private QqRobotPluginTestAccess() { }

    public static QqLinkService.Accounts accounts(PluginUserService users) {
        return QqRobotPlugin.linkAccounts(users);
    }

    public static QqLinkService.Groups groups(SettingsService settings) {
        return QqRobotPlugin.linkGroups(settings);
    }
}

package online.yudream.plugin.qqbotautomation.bootstrap;

import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginRoute;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.base.plugin.spi.system.command.PluginCommandDefinition;
import online.yudream.base.plugin.spi.system.messaging.PluginInteractionFilter;
import online.yudream.plugin.qqbotautomation.application.service.AutomationPolicyService;
import online.yudream.plugin.qqbotautomation.application.service.GroupAliasService;
import online.yudream.plugin.qqbotautomation.application.service.GroupDiagnosticsService;
import online.yudream.plugin.qqbotautomation.application.service.GroupModerationService;
import online.yudream.plugin.qqbotautomation.application.service.JoinVerificationService;
import online.yudream.plugin.qqbotautomation.application.service.MediaJobService;
import online.yudream.plugin.qqbotautomation.application.service.MediaStorageSettings;
import online.yudream.plugin.qqbotautomation.application.service.MuteCommandService;
import online.yudream.plugin.qqbotautomation.application.service.RiskMonitorService;
import online.yudream.plugin.qqbotautomation.interfaces.controller.QqbotAutomationController;
import online.yudream.plugin.qqbotautomation.interfaces.http.QqbotAutomationHttpFacade;

import online.yudream.plugin.qqbotautomation.application.service.ActivityPolicyService;
import online.yudream.plugin.qqbotautomation.application.service.GroupActivityService;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityStore;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityDirectory;
import online.yudream.plugin.qqbotautomation.interfaces.controller.ActivityAdminController;
import online.yudream.plugin.qqbotautomation.interfaces.http.ActivityAdminHttpFacade;
import online.yudream.plugin.qqbotautomation.application.service.CommunityCommandService;
import online.yudream.plugin.qqbotautomation.application.service.GroupMessageArchiveService;
import online.yudream.plugin.qqbotautomation.application.service.GroupNotificationService;
import online.yudream.plugin.qqbotautomation.application.service.GroupReportService;
import java.util.Map;
import online.yudream.plugin.qqbotautomation.interfaces.controller.CommunityController;
import online.yudream.plugin.qqbotautomation.interfaces.http.CommunityHttpFacade;
import java.util.Set;

@PluginSpec(code = QqbotAutomationPlugin.CODE, name = "QQ 群自动化", version = "1.10.0", description = "群消息搜索、举报处理、活跃度播报、分级禁言与媒体任务")
@PluginPermissions({@PluginPermission(code = QqbotAutomationPlugin.MANAGE_PERMISSION, name = "管理 QQ 群自动化", module = "平台插件", description = "维护群策略、媒体任务与自动审核"),
        @PluginPermission(code = QqbotAutomationPlugin.MUTE_PERMISSION, name = "使用群禁言指令", module = "平台插件", description = "在启用禁言指令的群内按等级随机禁言指定成员"),
        @PluginPermission(code = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION, name = "查看群活跃度", module = "平台插件", description = "查看群活跃度设置、成员记录和播报记录"),
        @PluginPermission(code = QqbotAutomationPlugin.ACTIVITY_EDIT_PERMISSION, name = "配置群活跃度", module = "平台插件", description = "维护活跃度默认策略、群级覆盖、成员同步与备注"),
        @PluginPermission(code = QqbotAutomationPlugin.ACTIVITY_PURGE_PERMISSION, name = "清除群活跃度记录", module = "平台插件", description = "永久清除指定群的成员观察记录"),
        @PluginPermission(code = QqbotAutomationPlugin.ACTIVITY_SEND_PERMISSION, name = "发送群活跃度播报", module = "平台插件", description = "手动播报或重置指定群的今日调度状态"),
        @PluginPermission(code = QqbotAutomationPlugin.ACTIVITY_USE_PERMISSION, name = "使用群活跃度查询", module = "平台插件", description = "通过群聊指令查看当前群的活跃度，不授予后台跨群访问")})
@PluginFrontend(moduleName = "qqbotAutomation", menuTitle = "QQ 群自动化", menuIcon = "i-ri:chat-settings-line", menuSort = 66, styles = {"style.css"}, routes = {
        @PluginRoute(path = "/platform/plugins/qqbot-automation/admin/policies", name = "platform-plugin-qqbot-automation-policies", title = "群自动化策略", icon = "i-ri:settings-3-line", component = "qqbot-automation/Policies", permission = QqbotAutomationPlugin.MANAGE_PERMISSION, sort = 10),
        @PluginRoute(path = "/platform/plugins/qqbot-automation/admin/media-jobs", name = "platform-plugin-qqbot-automation-media-jobs", title = "媒体任务", icon = "i-ri:download-cloud-2-line", component = "qqbot-automation/MediaJobs", permission = QqbotAutomationPlugin.MANAGE_PERMISSION, sort = 20),
        @PluginRoute(path = "/platform/plugins/qqbot-automation/admin/activity", name = "platform-plugin-qqbot-automation-activity", title = "群活跃度", icon = "i-ri:bar-chart-line", component = "qqbot-automation/Activity", permission = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION, sort = 30),
        @PluginRoute(path = "/platform/plugins/qqbot-automation/admin/activity-settings", name = "platform-plugin-qqbot-automation-activity-settings", title = "活跃度设置", icon = "i-ri:timer-line", component = "qqbot-automation/ActivitySettings", permission = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION, sort = 31),
        @PluginRoute(path = "/platform/plugins/qqbot-automation/admin/activity-runs", name = "platform-plugin-qqbot-automation-activity-runs", title = "活跃度播报", icon = "i-ri:history-line", component = "qqbot-automation/ActivityRuns", permission = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION, sort = 32),
        @PluginRoute(path = "/platform/plugins/qqbot-automation/admin/reports", name = "platform-plugin-qqbot-automation-reports", title = "举报处理", icon = "i-ri:flag-line", component = "qqbot-automation/Reports", permission = QqbotAutomationPlugin.MANAGE_PERMISSION, sort = 40),
        @PluginRoute(path = "/platform/plugins/qqbot-automation/admin/messages", name = "platform-plugin-qqbot-automation-messages", title = "群消息检索", icon = "i-ri:search-line", component = "qqbot-automation/Messages", permission = QqbotAutomationPlugin.MANAGE_PERMISSION, sort = 50)
})
public class QqbotAutomationPlugin implements YuDreamPlugin {
    public static final String CODE = "qqbot-automation";
    public static final String MANAGE_PERMISSION = "plugin:qqbot-automation:manage";

    public static final String MUTE_PERMISSION = "plugin:qqbot-automation:execute";

    public static final String ACTIVITY_VIEW_PERMISSION = "plugin:qqbot-automation:view";
    public static final String ACTIVITY_EDIT_PERMISSION = "plugin:qqbot-automation:edit";
    public static final String ACTIVITY_PURGE_PERMISSION = "plugin:qqbot-automation:purge";
    public static final String ACTIVITY_SEND_PERMISSION = "plugin:qqbot-automation:send";
    public static final String ACTIVITY_USE_PERMISSION = "plugin:qqbot-automation:use";

    @Override
    public void onEnable(PluginContext context) {
        AutomationPolicyService policies = new AutomationPolicyService(context.documents());
        policies.migrateLegacyPolicies();
        MediaStorageSettings mediaSettings = new MediaStorageSettings(context.secrets());
        mediaSettings.migrateLegacyEnvironment();
        GroupModerationService moderation = new GroupModerationService(context.framework());
        GroupMessageArchiveService archive = new GroupMessageArchiveService(context.documents(), policies);
        GroupNotificationService notifications = new GroupNotificationService(context.framework());
        GroupReportService reports = new GroupReportService(policies, archive, context.documents(), context.framework(), moderation, notifications);
        CommunityCommandService community = new CommunityCommandService(context.framework(), archive, reports);
        context.onDispose(archive::close);
        context.onDispose(notifications::close);
        context.onDispose(reports::close);
        context.onDispose(community::close);
        context.registerHttpController(new CommunityController(new CommunityHttpFacade(reports, archive, context.framework().security())));
        for (var command : Map.of("search", "搜消息", "mentions", "谁at我", "mentions-cn", "谁艾特我", "mentions-symbol", "谁@我", "report", "举报", "report-alias", "举办").entrySet())
            context.onDispose(context.commands().register(new PluginCommandDefinition("qqbot-automation.community." + command.getKey(),
                    command.getValue(), command.getValue(), "", "本群消息搜索或引用举报；/搜消息 关键词、/谁at我、回复原消息后 /举报 原因", true), community::handle));
        for (var command : Map.of("review", "处理举报", "revoke", "撤销警告", "warn", "警告").entrySet())
            context.onDispose(context.commands().register(new PluginCommandDefinition("qqbot-automation.review." + command.getKey(),
                    command.getValue(), command.getValue(), MANAGE_PERMISSION, "本群举报确认、驳回及警告撤销；需绑定系统管理账号", false), community::handle));
        context.interactions().onMessage(new PluginInteractionFilter(Set.of("message_receive", "group_message_recall", "message_recall"),
                "milky", null, null), community::observe);
        MuteCommandService muteCommands = new MuteCommandService(policies, context.framework(), moderation, context.documents());
        context.onDispose(muteCommands::close);
        context.onDispose(context.commands().register(new PluginCommandDefinition("qqbot-automation.mute", "禁言", "分级随机禁言",
                MUTE_PERMISSION, "/禁言 @成员 [等级]，省略等级使用 1 级；Milky 支持 QQ 号参数", false), muteCommands::handle));
        JoinVerificationService verification = new JoinVerificationService(policies, context.framework(), moderation, new online.yudream.plugin.qqbotautomation.application.service.WebsiteAdmissionService(context));
        MediaJobService mediaJobs = new MediaJobService(policies, context.documents(), context.framework(), mediaSettings);
        context.onDispose(mediaJobs::close);
        context.onDispose(verification::close);
        RiskMonitorService riskMonitor = new RiskMonitorService(policies, context.documents(), context.framework(), moderation);
        context.onDispose(riskMonitor::close);
        GroupDiagnosticsService diagnostics = new GroupDiagnosticsService(policies, context.framework());
        context.onDispose(diagnostics::close);
        GroupAliasService groupAliases = new GroupAliasService(context.documents(), context.framework());
        context.registerHttpController(new QqbotAutomationController(new QqbotAutomationHttpFacade(policies, mediaJobs, context.framework(), mediaSettings, groupAliases, diagnostics, new online.yudream.plugin.qqbotautomation.application.service.MediaPlatformSessionService(context.framework()))));
        ActivityStore activityStore = new ActivityStore(context.documents());
        ActivityPolicyService activityPolicies = new ActivityPolicyService(activityStore);
        ActivityDirectory activityDirectory = new ActivityDirectory(context.framework());
        GroupActivityService activity = new GroupActivityService(activityStore, activityPolicies, activityDirectory, context.framework());
        context.onDispose(activity::close);
        context.registerHttpController(new ActivityAdminController(new ActivityAdminHttpFacade(activityPolicies, activity, activityDirectory, groupAliases)));
        context.interactions().onMessage(new PluginInteractionFilter(Set.of("message_receive"), null, null, null), activity::handle);
        context.onDispose(context.commands().register(new PluginCommandDefinition("qqbot-automation.activity", "聊天检测", "查看本群活跃度",
                ACTIVITY_USE_PERMISSION, "/聊天检测，查看当前群的成员活跃度", false), activity::queryCommand));
        context.onDispose(context.commands().register(new PluginCommandDefinition("qqbot-automation.activity-reset", "重置检测", "重置本群今日活跃度播报",
                ACTIVITY_SEND_PERMISSION, "/重置检测，允许当前群在今日设定时间后重新检查播报", false), activity::resetCommand));
        activity.start();
        context.interactions().onNative(new PluginInteractionFilter(Set.of("group_request"), "milky", null, null), verification::handle);
        context.interactions().onMessage(new PluginInteractionFilter(Set.of("message_receive"), "milky", null, null), mediaJobs::handle);
        context.interactions().onMessage(new PluginInteractionFilter(Set.of("message_receive"), "milky", null, null), riskMonitor::handle);
    }
}

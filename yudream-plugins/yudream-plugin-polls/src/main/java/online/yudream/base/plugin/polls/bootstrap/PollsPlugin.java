package online.yudream.base.plugin.polls.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.polls.application.EligibilityService;
import online.yudream.base.plugin.polls.application.PollService;
import online.yudream.base.plugin.polls.application.ProposalService;
import online.yudream.base.plugin.polls.application.SettingsService;
import online.yudream.base.plugin.polls.application.UserLabels;
import online.yudream.base.plugin.polls.infrastructure.BallotRepository;
import online.yudream.base.plugin.polls.infrastructure.JsonSupport;
import online.yudream.base.plugin.polls.infrastructure.PollRepository;
import online.yudream.base.plugin.polls.infrastructure.ProposalRepository;
import online.yudream.base.plugin.polls.interfaces.PollsAdminController;
import online.yudream.base.plugin.polls.interfaces.PollsMeController;
import online.yudream.base.plugin.polls.risk.RiskGuard;
import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginRoute;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;

/**
 * 投票插件入口。
 *
 * <p>装配顺序：设置 → 仓储 → 风控 → 资格 → 用例 → 控制器。
 * 插件的全部可配置项声明在 {@code settings-schema.json}，管理端「插件设置」页据此自动渲染，
 * 不依赖前端硬编码字段。</p>
 */
@PluginSpec(code = PollsPlugin.CODE, name = "投票", version = PollsPlugin.VERSION,
        description = "单选/多选投票、玩家提案审核，支持功能开关、参数配置与统一风控（限频、每日额度、冷却、IP 黑名单）")
@PluginPermissions({
        @PluginPermission(code = PollsPlugin.USE_PERMISSION, name = "参与投票", module = "投票",
                description = "查看投票、查询自己的参与资格、提交投票与发起投票申请"),
        @PluginPermission(code = PollsPlugin.MANAGE_PERMISSION, name = "管理投票", module = "投票",
                description = "创建/编辑/关闭投票、审核玩家提案、查看投票人明细与插件设置")
})
@PluginFrontend(moduleName = "polls", menuTitle = "投票", menuIcon = "i-ri:bar-chart-2-line", menuSort = 76,
        styles = {"style.css"}, routes = {
        @PluginRoute(path = "/platform/plugins/polls", name = "platform-plugin-polls-list", title = "投票列表",
                icon = "i-ri:bar-chart-2-line", component = "polls/List", permission = PollsPlugin.USE_PERMISSION, sort = 10),
        @PluginRoute(path = "/platform/plugins/polls/propose", name = "platform-plugin-polls-propose", title = "发起投票",
                icon = "i-ri:add-circle-line", component = "polls/Propose", permission = PollsPlugin.USE_PERMISSION, sort = 20),
        @PluginRoute(path = "/platform/plugins/polls/admin", name = "platform-plugin-polls-admin", title = "投票管理",
                icon = "i-ri:settings-3-line", component = "polls/Admin", permission = PollsPlugin.MANAGE_PERMISSION, sort = 90),
        @PluginRoute(path = "/platform/plugins/polls/admin/proposals", name = "platform-plugin-polls-admin-proposals",
                title = "提案审核", icon = "i-ri:inbox-archive-line", component = "polls/AdminProposals",
                permission = PollsPlugin.MANAGE_PERMISSION, sort = 91),
        @PluginRoute(path = "/platform/plugins/polls/admin/settings", name = "platform-plugin-polls-admin-settings",
                title = "投票设置", icon = "i-ri:equalizer-2-line", component = "polls/AdminSettings",
                permission = PollsPlugin.MANAGE_PERMISSION, sort = 92)
})
public final class PollsPlugin implements YuDreamPlugin {
    public static final String CODE = "polls";
    public static final String VERSION = "0.1.4";
    public static final String USE_PERMISSION = "plugin:polls:use";
    public static final String MANAGE_PERMISSION = "plugin:polls:manage";

    @Override
    public void onEnable(PluginContext context) {
        JsonSupport json = new JsonSupport(new ObjectMapper());

        SettingsService settings = new SettingsService(context.documents(), json);
        PollRepository pollRepository = new PollRepository(context.documents());
        BallotRepository ballotRepository = new BallotRepository(context.documents());
        ProposalRepository proposalRepository = new ProposalRepository(context.documents());

        RiskGuard riskGuard = new RiskGuard(context.documents(), settings);
        UserLabels userLabels = new UserLabels(context.framework());
        EligibilityService eligibility = new EligibilityService(context, proposalRepository);
        PollService pollService = new PollService(pollRepository, ballotRepository, settings, riskGuard, eligibility);
        ProposalService proposalService = new ProposalService(proposalRepository, pollService, settings,
                eligibility, riskGuard);

        context.exposeService(online.yudream.base.plugin.polls.api.PollsApi.class, pollService);
        context.registerHttpController(new PollsMeController(pollService, proposalService, settings,
                userLabels, json));
        context.registerHttpController(new PollsAdminController(pollService, proposalService, settings,
                userLabels, json));
    }
}

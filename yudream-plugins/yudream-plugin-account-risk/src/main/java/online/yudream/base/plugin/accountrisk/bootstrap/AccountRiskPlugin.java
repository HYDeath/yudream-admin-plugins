package online.yudream.base.plugin.accountrisk.bootstrap;

import online.yudream.base.plugin.accountrisk.api.AccountRiskApi;
import online.yudream.base.plugin.accountrisk.application.RiskService;
import online.yudream.base.plugin.accountrisk.infrastructure.RiskRepository;
import online.yudream.base.plugin.accountrisk.interfaces.RiskController;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;

@PluginSpec(code = AccountRiskPlugin.CODE, name = "账号风控", version = AccountRiskPlugin.VERSION,
        description = "账号身份风险信号、风险决策和人工复核，不处理 QQ 群消息内容风险")
@PluginPermissions({
        @PluginPermission(code = AccountRiskPlugin.USE_PERMISSION, name = "查看账号风控", module = "账号风控", description = "查看自己的风险状态"),
        @PluginPermission(code = AccountRiskPlugin.MANAGE_PERMISSION, name = "管理账号风控", module = "账号风控", description = "评估、标记和复核用户风险")
})
public final class AccountRiskPlugin implements YuDreamPlugin {
    public static final String CODE = "account-risk";
    public static final String VERSION = "0.1.0";
    public static final String USE_PERMISSION = "plugin:account-risk:use";
    public static final String MANAGE_PERMISSION = "plugin:account-risk:manage";

    @Override
    public void onEnable(PluginContext context) {
        RiskService service = new RiskService(new RiskRepository(context.documents()));
        context.exposeService(AccountRiskApi.class, service);
        context.registerHttpController(new RiskController(service));
    }
}

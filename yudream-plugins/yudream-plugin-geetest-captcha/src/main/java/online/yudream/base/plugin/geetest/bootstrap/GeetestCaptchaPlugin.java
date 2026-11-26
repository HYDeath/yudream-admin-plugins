package online.yudream.base.plugin.geetest.bootstrap;

import online.yudream.base.plugin.geetest.application.GeetestAuditService;
import online.yudream.base.plugin.geetest.application.GeetestChallengeService;
import online.yudream.base.plugin.geetest.application.GeetestIdentityProvider;
import online.yudream.base.plugin.geetest.application.GeetestRegisterGuard;
import online.yudream.base.plugin.geetest.application.GeetestRiskService;
import online.yudream.base.plugin.geetest.application.GeetestSettingsService;
import online.yudream.base.plugin.geetest.application.GeetestTicketService;
import online.yudream.base.plugin.geetest.application.GeetestValidateClient;
import online.yudream.base.plugin.geetest.interfaces.controller.GeetestAdminController;
import online.yudream.base.plugin.geetest.interfaces.controller.GeetestCaptchaController;
import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginRoute;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.base.plugin.spi.system.auth.IdentityVerificationProvider;
import online.yudream.base.plugin.spi.system.auth.RegisterInterceptor;

/**
 * 人机验证插件：为注册流程接入极验 4.0（GeeTest v4）。
 *
 * <p>三道口子：</p>
 * <ol>
 *   <li><b>在线</b>：前端 initGeetest4 完成验证 → 插件端点做服务端二次校验
 *       （sign_token + HMAC-SHA256）→ 签发按账号绑定的一次性票据；</li>
 *   <li><b>离线降级</b>：极验不可达时按官方建议放行，但落降级标记票据并审计；
 *       后台可强制切到纯离线模式（本地挑战 + 一次性票据）；</li>
 *   <li><b>注册门禁</b>：宿主 {@link RegisterInterceptor} 在创建账号前核销票据，
 *       缺失/过期/已用一律拒绝。</li>
 * </ol>
 *
 * <p>密钥只来自宿主配置中心或 {@code YUDREAM_GEETEST_CAPTCHA_KEY}
 * 环境变量，源码与仓库内不存在任何 captchaId / captchaKey。</p>
 */
@PluginSpec(
        code = GeetestCaptchaPlugin.CODE,
        name = "geetest-captcha",
        version = GeetestCaptchaPlugin.VERSION,
        description = "注册流程的极验 4.0 人机校验：服务端二次校验、离线降级与失败审计。"
)
@PluginPermissions({
        @PluginPermission(
                code = GeetestCaptchaPlugin.MANAGE_PERMISSION,
                name = "管理人机验证",
                module = "平台插件",
                description = "配置极验参数、离线开关、风控阈值与白名单，并查看失败审计"
        )
})
@PluginFrontend(
        moduleName = "geetestCaptcha",
        menuTitle = "人机验证",
        menuIcon = "i-ri:shield-keyhole-line",
        menuSort = 62,
        styles = {"style.css"},
        routes = {
                @PluginRoute(
                        path = "/platform/plugins/geetest-captcha/admin",
                        name = "platform-plugin-geetest-captcha-admin",
                        title = "人机验证",
                        icon = "i-ri:shield-keyhole-line",
                        component = "geetest-captcha/Admin",
                        permission = GeetestCaptchaPlugin.MANAGE_PERMISSION,
                        sort = 62
                )
        }
)
public class GeetestCaptchaPlugin implements YuDreamPlugin {

    public static final String CODE = "geetest-captcha";
    public static final String VERSION = "0.1.0";
    public static final String MANAGE_PERMISSION = "plugin:geetest-captcha:manage";

    /**
     * 注册扩展点优先级：数值小者先执行。取 100 让其它门禁（学历核验等）
     * 排在前面，人机验证作为最后一道，避免无谓的挑战开销。
     */
    private static final int REGISTER_GUARD_PRIORITY = 100;

    @Override
    public void onEnable(PluginContext context) {
        GeetestSettingsService settingsService =
                new GeetestSettingsService(context.documents(), context.secrets());
        GeetestTicketService tickets = new GeetestTicketService(context.documents());
        GeetestChallengeService challenges = new GeetestChallengeService(context.documents());
        GeetestRiskService risk = new GeetestRiskService(context.documents());
        GeetestAuditService audit = new GeetestAuditService(context.documents());

        context.registerExtension(RegisterInterceptor.class,
                new GeetestRegisterGuard(settingsService, tickets, risk), REGISTER_GUARD_PRIORITY);
        // 注册页接入点：让宿主注册页把本插件的 RegisterForm 面板列为可选核验方式。
        // check() 只读判断票据是否存在，消费只发生在上面那个拦截器里。
        context.registerExtension(IdentityVerificationProvider.class,
                new GeetestIdentityProvider(settingsService, tickets));

        context.registerHttpController(new GeetestCaptchaController(
                settingsService, new GeetestValidateClient(), tickets, challenges, risk, audit));
        context.registerHttpController(new GeetestAdminController(settingsService, audit, context.documents()));
    }
}

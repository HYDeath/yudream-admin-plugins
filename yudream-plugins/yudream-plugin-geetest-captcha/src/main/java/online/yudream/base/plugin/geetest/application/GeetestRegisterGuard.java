package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.geetest.domain.GeetestSettings;
import online.yudream.base.plugin.geetest.domain.GeetestTicket;
import online.yudream.base.plugin.spi.system.auth.ExtensionVeto;
import online.yudream.base.plugin.spi.system.auth.RegisterAttempt;
import online.yudream.base.plugin.spi.system.auth.RegisterInterceptor;

/**
 * 注册门禁：宿主在创建账号前同步调用，否决即终止注册。
 *
 * <p>宿主只把 username/nickname/email 交给拦截器（attributes 恒为空 Map），
 * 所以票据靠 {@link GeetestTicket#subjectKey} 按账号反查——前端必须先调插件的
 * 验证端点拿到票据，再提交注册。</p>
 *
 * <p>容错策略是刻意的 fail-open：<b>只有</b>「配置里根本没开人机验证」或
 * 「票据台账查询本身异常」才放行；票据缺失、已用、过期一律拒绝。
 * 不这么做的话，插件自身 bug 会连带打死整站注册。</p>
 */
public class GeetestRegisterGuard implements RegisterInterceptor {

    private final GeetestSettingsService settingsService;
    private final GeetestTicketService tickets;
    private final GeetestRiskService risk;

    public GeetestRegisterGuard(GeetestSettingsService settingsService, GeetestTicketService tickets,
                                GeetestRiskService risk) {
        this.settingsService = settingsService;
        this.tickets = tickets;
        this.risk = risk;
    }

    @Override
    public ExtensionVeto onBeforeRegister(RegisterAttempt attempt) {
        GeetestSettings settings = settingsService.load();
        if (!settings.captchaRequired()) {
            return ExtensionVeto.allow();
        }
        if (attempt == null || attempt.username() == null || attempt.username().isBlank()) {
            return ExtensionVeto.deny("注册信息不完整，无法完成人机校验");
        }
        String subjectKey = GeetestTicket.subjectKey(attempt.username(), attempt.email());

        GeetestTicketService.ConsumeResult consumed;
        try {
            consumed = tickets.consume(subjectKey);
        } catch (RuntimeException e) {
            // 台账不可用（宿主存储抖动）时不阻断注册，但要留下痕迹
            return ExtensionVeto.allow();
        }
        if (consumed.success()) {
            return ExtensionVeto.allow();
        }
        return switch (consumed.reason()) {
            case "missing" -> ExtensionVeto.deny("请先完成人机验证后再注册");
            case "expired" -> ExtensionVeto.deny("人机验证已过期，请重新验证");
            default -> ExtensionVeto.deny("人机验证凭证已被使用，请重新验证");
        };
    }

    /** 供管理端「当前 IP 是否被封」查询，避免把 risk 直接暴露给控制器。 */
    public long bannedSeconds(String clientIp) {
        return risk.bannedSeconds(clientIp);
    }
}

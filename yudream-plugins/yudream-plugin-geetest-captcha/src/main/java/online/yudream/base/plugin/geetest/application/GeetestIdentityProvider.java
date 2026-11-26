package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.geetest.domain.GeetestSettings;
import online.yudream.base.plugin.geetest.domain.GeetestTicket;
import online.yudream.base.plugin.spi.system.auth.IdentityVerificationMethod;
import online.yudream.base.plugin.spi.system.auth.IdentityVerificationProvider;
import online.yudream.base.plugin.spi.system.auth.IdentityVerificationResult;
import online.yudream.base.plugin.spi.system.auth.VerificationSubject;

/**
 * 注册页接入点：把人机验证注册成一种「核验方式」。
 *
 * <p>宿主的注册页通过 {@code GET /api/user/register/verification-methods} 拿到
 * 可用核验方式，并按 {@code {code}/RegisterForm} 加载插件导出的组件——这是前端
 * 面板唯一可挂载的位置，所以即便本插件的主门禁是 {@link GeetestRegisterGuard}，
 * 也必须提供这个 provider。</p>
 *
 * <p>职责严格分开：{@code check()} 只读地判断「该主体当前有没有未消费票据」，
 * <b>绝不消费票据</b>——消费唯一发生在注册拦截器里，否则同一张票会被核销两次。</p>
 */
public class GeetestIdentityProvider implements IdentityVerificationProvider {

    public static final String METHOD_CODE = "geetest";

    private final GeetestSettingsService settingsService;
    private final GeetestTicketService tickets;

    public GeetestIdentityProvider(GeetestSettingsService settingsService, GeetestTicketService tickets) {
        this.settingsService = settingsService;
        this.tickets = tickets;
    }

    @Override
    public IdentityVerificationMethod method() {
        return new IdentityVerificationMethod(
                METHOD_CODE,
                "人机验证",
                "拖动完成一次人机验证，防止批量注册",
                "i-ri:shield-keyhole-line",
                90);
    }

    @Override
    public IdentityVerificationResult check(VerificationSubject subject) {
        GeetestSettings settings = settingsService.load();
        if (!settings.captchaRequired()) {
            return IdentityVerificationResult.passed();
        }
        if (subject == null) {
            return IdentityVerificationResult.unverified("请先完成人机验证");
        }
        String subjectKey = GeetestTicket.subjectKey(subject.username(), subject.email());
        GeetestTicket ticket = tickets.find(subjectKey).orElse(null);
        if (ticket == null) {
            return IdentityVerificationResult.unverified("请先完成人机验证");
        }
        if (ticket.consumedValue()) {
            return IdentityVerificationResult.unverified("人机验证凭证已被使用，请重新验证");
        }
        if (ticket.expired(System.currentTimeMillis())) {
            return IdentityVerificationResult.unverified("人机验证已过期，请重新验证");
        }
        return IdentityVerificationResult.passed();
    }
}

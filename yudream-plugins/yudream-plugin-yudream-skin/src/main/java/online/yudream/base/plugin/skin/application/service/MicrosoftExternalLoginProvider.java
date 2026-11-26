package online.yudream.base.plugin.skin.application.service;

import online.yudream.base.plugin.spi.system.auth.PluginExternalLoginAuthorizeRequest;
import online.yudream.base.plugin.spi.system.auth.PluginExternalLoginDescriptor;
import online.yudream.base.plugin.spi.system.auth.PluginExternalLoginExchangeRequest;
import online.yudream.base.plugin.spi.system.auth.PluginExternalLoginIdentity;
import online.yudream.base.plugin.spi.system.auth.PluginExternalLoginPresentation;
import online.yudream.base.plugin.spi.system.auth.PluginExternalLoginProvider;

import java.util.List;

/**
 * 微软账号（Minecraft 正版）登录：复用正版绑定的 Azure 应用与 Microsoft → Xbox → XSTS → Minecraft 链。
 *
 * <p>只有已在站点完成正版绑定的玩家能登录：身份 = 官方 UUID，所属站点用户 = 正版绑定的 owner
 * （经官方链路证明，按 SPI 2.29 authenticatedUserId 交给宿主）。不自动注册，也不走 BIND_REQUIRED。</p>
 *
 * <p>流程：宿主 authorize → {@link #authorizationUrl}（PKCE verifier 以宿主 state 为键保存）→ Microsoft 回跳本插件
 * {@code /official-login/callback} 落点（在这里跑完官方链路；未绑定时直接展示中文指引页，避免宿主把插件异常
 * 统一显示为「系统内部错误」）→ 落点签发一次性票据并转交站点 {@code /external-login/callback} →
 * 宿主 callback → {@link #exchange} 消费票据。启动器 flow 由站点回调页的 flow-owner 询问转交 ymcl-adapter。</p>
 */
public final class MicrosoftExternalLoginProvider implements PluginExternalLoginProvider {

    public static final String PROVIDER_CODE = "microsoft";
    public static final String TYPE = "oauth2";
    public static final String DISPLAY_NAME = "微软账号";
    public static final String ICON = "i-ri:microsoft-fill";
    public static final int SORT = 85;

    private final OfficialBindService service;

    public MicrosoftExternalLoginProvider(OfficialBindService service) {
        this.service = service;
    }

    @Override
    public PluginExternalLoginDescriptor descriptor() {
        return new PluginExternalLoginDescriptor(PROVIDER_CODE, DISPLAY_NAME, ICON, List.of(TYPE), SORT);
    }

    @Override
    public PluginExternalLoginPresentation presentation() {
        return PluginExternalLoginPresentation.ICON;
    }

    @Override
    public boolean enabled() {
        return service.loginActive();
    }

    @Override
    public String authorizationUrl(PluginExternalLoginAuthorizeRequest request) {
        requireType(request.platformType());
        return service.loginAuthorizeUrl(request.state(), System.currentTimeMillis());
    }

    @Override
    public PluginExternalLoginIdentity exchange(PluginExternalLoginExchangeRequest request) {
        requireType(request.platformType());
        OfficialBindService.LoginIdentity identity =
                service.loginExchange(request.ticket(), request.state(), System.currentTimeMillis());
        // 头像留空：不把官方 UUID 交给第三方头像服务。
        return new PluginExternalLoginIdentity(identity.officialUuid(), identity.officialName(), "", "", "",
                identity.ownerId());
    }

    private static void requireType(String type) {
        if (type != null && !type.isBlank() && !TYPE.equals(type)) {
            throw new IllegalStateException("微软账号登录不支持该平台类型");
        }
    }
}

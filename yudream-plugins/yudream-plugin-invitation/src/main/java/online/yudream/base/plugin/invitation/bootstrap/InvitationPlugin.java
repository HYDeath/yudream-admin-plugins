package online.yudream.base.plugin.invitation.bootstrap;

import online.yudream.base.plugin.invitation.api.InvitationApi;
import online.yudream.base.plugin.invitation.application.InvitationService;
import online.yudream.base.plugin.invitation.infrastructure.InvitationRepository;
import online.yudream.base.plugin.invitation.interfaces.InvitationController;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;

@PluginSpec(code = InvitationPlugin.CODE, name = "邀请系统", version = InvitationPlugin.VERSION,
        description = "自定义邀请码、邀请关系、在线时长达标；奖励由 reward-delivery 发放")
@PluginPermissions({
        @PluginPermission(code = InvitationPlugin.USE_PERMISSION, name = "使用邀请系统", module = "邀请系统", description = "查看和修改自己的邀请码、填写邀请人"),
        @PluginPermission(code = InvitationPlugin.MANAGE_PERMISSION, name = "管理邀请系统", module = "邀请系统", description = "核对重复邀请关系")
})
public final class InvitationPlugin implements YuDreamPlugin {
    public static final String CODE = "invitation", VERSION = "0.3.0";
    public static final String USE_PERMISSION = "plugin:invitation:use", MANAGE_PERMISSION = "plugin:invitation:manage";

    @Override
    public void onEnable(PluginContext context) {
        var service = new InvitationService(context, new InvitationRepository(context.documents()));
        context.exposeService(InvitationApi.class, service);
        context.registerHttpController(new InvitationController(service));
    }
}

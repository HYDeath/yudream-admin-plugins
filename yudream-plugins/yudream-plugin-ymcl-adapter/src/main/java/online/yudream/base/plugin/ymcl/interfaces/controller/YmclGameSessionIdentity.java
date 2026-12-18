package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.registrationprovision.api.WebsitePrimaryAdmission;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.ymcl.application.service.YmclGameSessionService;

import java.util.Optional;

/**
 * 皮肤站 / 注册落地类型只出现在本类，由控制器按需加载（与 YmclSkinWardrobeHandlers 同一约束：
 * 控制器签名不含外部插件类型，未安装对应插件时注册期不会解析失败）。
 */
final class YmclGameSessionIdentity {

    enum Ownership { OWNED, NOT_OWNED, UNAVAILABLE }

    private YmclGameSessionIdentity() {
    }

    static Ownership owns(PluginContext context, long userId, String profileUuid) {
        if (!context.dependencyAvailable("yudream-skin")) {
            return Ownership.UNAVAILABLE;
        }
        Optional<PluginSkinService> skin = context.service("yudream-skin", PluginSkinService.class);
        if (skin.isEmpty()) {
            return Ownership.UNAVAILABLE;
        }
        for (PluginSkinProfile profile : skin.get().findProfilesByOwner(String.valueOf(userId))) {
            if (profileUuid.equals(YmclGameSessionService.canonicalUuid(profile.uuid()))) {
                return Ownership.OWNED;
            }
        }
        return Ownership.NOT_OWNED;
    }

    /** 因「须在 QQ 群内」不能进服的原因；没有开启该要求、或注册落地插件不支持时为空（免密查询与进服检查仍会拦截）。 */
    static Optional<String> entryRefusal(PluginContext context, String profileUuid) {
        if (!context.dependencyAvailable("registration-provision")) {
            return Optional.empty();
        }
        try {
            return context.service("registration-provision", WebsitePrimaryAdmission.class)
                    .flatMap(api -> api.entryRefusal(profileUuid));
        } catch (LinkageError olderProvision) {
            return Optional.empty();
        }
    }

    /** 已停用 / 账号禁用 / 未通过审核的角色不给免密；注册落地插件不可用时按拒绝处理（失效关闭）。 */
    static boolean denied(PluginContext context, String player, String profileUuid) {
        if (!context.dependencyAvailable("registration-provision")) {
            return true;
        }
        Optional<WebsitePrimaryAdmission> api = context.service("registration-provision", WebsitePrimaryAdmission.class);
        if (api.isEmpty()) {
            return true;
        }
        return api.get().decision(player, profileUuid) == WebsitePrimaryAdmission.Decision.DENIED;
    }
}

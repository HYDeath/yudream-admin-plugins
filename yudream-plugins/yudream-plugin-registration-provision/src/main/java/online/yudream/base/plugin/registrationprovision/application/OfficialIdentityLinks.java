package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.accountidentity.api.AccountIdentityApi;
import online.yudream.base.plugin.spi.core.PluginContext;

/**
 * 正版身份登记（account-identity 的 official-minecraft / mojang）。启动器判断「正版账号是否已开通」只认这条关联，
 * 所以官网「我是正版玩家」开通、停用后重新开通、转回离线都要同步。
 * account-identity 的类型只出现在本类；它缺失或版本过旧时抛 IllegalStateException / LinkageError，由调用方记日志。
 */
final class OfficialIdentityLinks {
    static final String SOURCE = "registration-provision";

    private OfficialIdentityLinks() {
    }

    static void link(PluginContext context, String owner, String officialUuid, String name) {
        api(context).upsertOfficial(owner, officialUuid, name, SOURCE);
    }

    static void release(PluginContext context, String owner, String officialUuid) {
        api(context).releaseOfficial(owner, officialUuid);
    }

    private static AccountIdentityApi api(PluginContext context) {
        if (!context.dependencyAvailable("account-identity")) throw new IllegalStateException("account-identity 未启用");
        return context.service("account-identity", AccountIdentityApi.class)
                .orElseThrow(() -> new IllegalStateException("account-identity 未提供服务"));
    }
}

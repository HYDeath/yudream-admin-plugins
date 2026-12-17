package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.core.PluginContext;

import java.util.Optional;

/** 包装 {@link YmclOfficialAccounts}：依赖插件缺失或版本不匹配（LinkageError）时转为「查询不可用」，不影响适配器其它功能。 */
public final class YmclOfficialAccountsGate {

    private YmclOfficialAccountsGate() {
    }

    public static Optional<YmclOfficialResolveController.LinkedAccount> find(PluginContext context, String officialUuid) {
        try {
            return YmclOfficialAccounts.find(context, officialUuid);
        } catch (YmclOfficialResolveController.LookupUnavailableException error) {
            throw error;
        } catch (LinkageError | RuntimeException error) {
            throw new YmclOfficialResolveController.LookupUnavailableException("正版关联查询失败", error);
        }
    }
}

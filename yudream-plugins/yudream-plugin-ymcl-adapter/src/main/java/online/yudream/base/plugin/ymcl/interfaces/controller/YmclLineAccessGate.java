package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;

/** 零 registration-review 类型的入口：审核插件类不可达（LinkageError）时只按发布权限放行。 */
public final class YmclLineAccessGate {

    private YmclLineAccessGate() {
    }

    public static boolean allLines(PluginContext context, PluginPrincipal principal) {
        try {
            return YmclLineAccess.allLines(context, principal);
        } catch (LinkageError error) {
            return principal != null && principal.userId() != null
                    && principal.hasPermission(YmclAdapterPlugin.PUBLISH_PERMISSION);
        }
    }
}

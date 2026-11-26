package online.yudream.base.plugin.epay.bootstrap;

import online.yudream.base.plugin.alipay.api.AlipayPaymentService;
import online.yudream.base.plugin.epay.application.EpayAppService;
import online.yudream.base.plugin.epay.infrastructure.EpayRepository;
import online.yudream.base.plugin.epay.infrastructure.PublicCallbackClient;
import online.yudream.base.plugin.epay.interfaces.EpayHttpFacade;
import online.yudream.base.plugin.epay.interfaces.controller.EpayAdminController;
import online.yudream.base.plugin.epay.interfaces.controller.EpayPublicController;
import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginRoute;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@PluginSpec(code = EpayPlugin.CODE, name = "易支付接口", version = "1.1.0", description = "兼容易支付 V1 的外部平台支付宝收款接口", dependencies = {"yudream-alipay"})
@PluginPermissions({
        @PluginPermission(code = EpayPlugin.VIEW_PERMISSION, name = "查看易支付", module = "支付与钱包", description = "查看商户、外部订单与接入说明"),
        @PluginPermission(code = EpayPlugin.CREATE_PERMISSION, name = "创建易支付商户", module = "支付与钱包", description = "创建商户并领取初始密钥"),
        @PluginPermission(code = EpayPlugin.EDIT_PERMISSION, name = "编辑易支付商户", module = "支付与钱包", description = "配置、停用商户及重置密钥"),
        @PluginPermission(code = EpayPlugin.SEND_PERMISSION, name = "重发易支付通知", module = "支付与钱包", description = "为已支付外部订单重试商户通知")
})
@PluginFrontend(moduleName = "yudreamEpay", menuTitle = "易支付", menuIcon = "i-ri:secure-payment-line", menuSort = 32, styles = {"style.css"}, routes = {
        @PluginRoute(path = "/platform/plugins/yudream-epay/merchants", name = "platform-plugin-yudream-epay-merchants", title = "易支付商户", icon = "i-ri:store-2-line", component = "yudream-epay/Merchants", permission = EpayPlugin.VIEW_PERMISSION, sort = 10),
        @PluginRoute(path = "/platform/plugins/yudream-epay/orders", name = "platform-plugin-yudream-epay-orders", title = "外部收款订单", icon = "i-ri:file-list-3-line", component = "yudream-epay/Orders", permission = EpayPlugin.VIEW_PERMISSION, sort = 20),
        @PluginRoute(path = "/platform/plugins/yudream-epay/integration", name = "platform-plugin-yudream-epay-integration", title = "易支付接入", icon = "i-ri:code-box-line", component = "yudream-epay/Integration", permission = EpayPlugin.VIEW_PERMISSION, sort = 30)
})
public final class EpayPlugin implements YuDreamPlugin {
    public static final String CODE = "yudream-epay";
    public static final String VIEW_PERMISSION = "plugin:yudream-epay:view";
    public static final String CREATE_PERMISSION = "plugin:yudream-epay:create";
    public static final String EDIT_PERMISSION = "plugin:yudream-epay:edit";
    public static final String SEND_PERMISSION = "plugin:yudream-epay:send";

    @Override
    public void onEnable(PluginContext context) {
        PublicCallbackClient callback = new PublicCallbackClient();
        var scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "epay-notification");
            thread.setDaemon(true);
            return thread;
        });
        context.onDispose(() -> {
            scheduler.shutdownNow();
            callback.close();
            scheduler.awaitTermination(10, TimeUnit.SECONDS);
        });
        EpayAppService service = new EpayAppService(new EpayRepository(context.documents()), context.secrets(),
                () -> context.service("yudream-alipay", AlipayPaymentService.class)
                        .orElseThrow(() -> new IllegalStateException("支付宝插件未提供收款服务，请安装 1.2.0 或更高版本")),
                context.framework(), callback);
        EpayHttpFacade http = new EpayHttpFacade(service);
        context.registerHttpController(new EpayPublicController(http));
        context.registerHttpController(new EpayAdminController(http));
        scheduler.scheduleWithFixedDelay(() -> {
            try { service.deliverDueNotifications(); }
            catch (RuntimeException ex) { System.getLogger(EpayPlugin.class.getName()).log(System.Logger.Level.WARNING, "易支付通知任务暂时失败，下轮重试"); }
        }, 5, 5, TimeUnit.SECONDS);
    }
}

package online.yudream.base.plugin.bilibilitriple.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.bilibilitriple.application.*;
import online.yudream.base.plugin.bilibilitriple.infrastructure.*;
import online.yudream.base.plugin.bilibilitriple.interfaces.*;
import online.yudream.base.plugin.bilibilitriple.risk.UpstreamGuard;
import online.yudream.base.plugin.spi.annotation.*;
import online.yudream.base.plugin.spi.core.*;

@PluginSpec(code=BilibiliTriplePlugin.CODE, name="B站三连", version=BilibiliTriplePlugin.VERSION, description="扫码会话、正式绑定与只读三连验证")
@PluginPermissions({
    @PluginPermission(code=BilibiliTriplePlugin.USE_PERMISSION,name="使用 B站三连",module="B站三连",description="扫码、确认绑定并验证自己账号的三连"),
    @PluginPermission(code=BilibiliTriplePlugin.MANAGE_PERMISSION,name="管理 B站三连",module="B站三连",description="配置视频、冷却和管理绑定")
})
@PluginFrontend(moduleName="bilibili-triple",menuTitle="B站三连",menuIcon="i-ri:bilibili-line",menuSort=79,styles={"style.css"},routes={
    @PluginRoute(path="/platform/plugins/bilibili-triple",name="platform-plugin-bilibili-triple",title="B站三连",component="bilibili-triple/Use",permission=BilibiliTriplePlugin.USE_PERMISSION,sort=10),
    @PluginRoute(path="/platform/plugins/bilibili-triple/admin",name="platform-plugin-bilibili-triple-admin",title="三连设置",component="bilibili-triple/Settings",permission=BilibiliTriplePlugin.MANAGE_PERMISSION,sort=90),
    @PluginRoute(path="/platform/plugins/bilibili-triple/bindings",name="platform-plugin-bilibili-triple-bindings",title="绑定管理",component="bilibili-triple/Bindings",permission=BilibiliTriplePlugin.MANAGE_PERMISSION,sort=91)
})
public final class BilibiliTriplePlugin implements YuDreamPlugin {
    public static final String CODE="bilibili-triple", VERSION="0.4.0";
    public static final String USE_PERMISSION="plugin:bilibili-triple:use", MANAGE_PERMISSION="plugin:bilibili-triple:manage";
    @Override public void onEnable(PluginContext context) {
        ObjectMapper mapper = new ObjectMapper(); Clock clock = Clock.systemUTC();
        SettingsService settings = new SettingsService(context, new JsonSupport(mapper));
        UpstreamGuard guard = new UpstreamGuard(context.documents(), settings, clock);
        BilibiliClient client = new BilibiliClient(mapper, guard, clock);
        context.onDispose(client);
        BindingRepository bindings = new BindingRepository(context.documents(), context.secrets(), mapper);
        MediaCache media = new MediaCache(context.documents(), client, clock);
        context.onDispose(media);
        LoginStore logins = new LoginStore(context.documents(), context.secrets(), mapper, clock);
        TripleService service = new TripleService(context.documents(), settings, client, bindings, new SessionVault(context.secrets(), mapper), clock,
                new UidRegistry(context.documents()), media, logins);
        service.auto().start();
        context.onDispose(service.auto());
        if (!logins.keyProblem().isEmpty()) System.getLogger(CODE).log(System.Logger.Level.WARNING, logins.keyProblem());
        var filled = service.backfill();
        System.getLogger(CODE).log(System.Logger.Level.INFO, "B 站 UID 登记：共 {0} 个，本次补录 {1} 个，冲突 {2} 个", filled.get("total"), filled.get("added"), filled.get("conflicts"));
        context.exposeService(BilibiliTripleApi.class, service);
        context.registerHttpController(new TripleMeController(service));
        context.registerHttpController(new TripleAdminController(settings, service, guard));
    }
}

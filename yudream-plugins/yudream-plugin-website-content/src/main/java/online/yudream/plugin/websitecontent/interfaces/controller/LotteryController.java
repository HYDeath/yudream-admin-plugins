package online.yudream.plugin.websitecontent.interfaces.controller;

import java.util.Map;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.*;
import online.yudream.plugin.websitecontent.application.LotteryService;
import online.yudream.plugin.websitecontent.bootstrap.WebsiteContentPlugin;
import online.yudream.plugin.websitecontent.domain.ContentException;

public final class LotteryController {
    private final LotteryService service;
    private final java.util.function.Supplier<java.util.List<Map<String,String>>> servers;
    public LotteryController(LotteryService service,java.util.function.Supplier<java.util.List<Map<String,String>>> servers) {
        this.service=service; this.servers=servers;
    }
    @PluginHttpEndpoint(method="GET",path="/admin/lottery-servers",permission=WebsiteContentPlugin.MANAGE)
    public PluginHttpResponse servers(){return HttpSupport.guard(() -> PluginHttpResponse.ok(servers.get()));}
    @PluginHttpEndpoint(method="GET",path="/admin/lotteries/{id}/deliveries",permission=WebsiteContentPlugin.MANAGE)
    public PluginHttpResponse deliveries(PluginHttpRequest r) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.deliveries(id(r),HttpSupport.positiveInt(r,"page",1))));
    }
    @PluginHttpEndpoint(method="GET",path="/public/lotteries")
    public PluginHttpResponse list() { return HttpSupport.guard(() -> PluginHttpResponse.ok(service.list())); }
    @PluginHttpEndpoint(method="GET",path="/public/lotteries/{id}")
    public PluginHttpResponse detail(PluginHttpRequest r) { return HttpSupport.guard(() -> PluginHttpResponse.ok(service.detail(id(r)))); }
    @PluginHttpEndpoint(method="GET",path="/public/lotteries/{id}/winners")
    public PluginHttpResponse winners(PluginHttpRequest r) { return HttpSupport.guard(() -> PluginHttpResponse.ok(service.winners(id(r)))); }
    @PluginHttpEndpoint(method="POST",path="/admin/lotteries",permission=WebsiteContentPlugin.MANAGE)
    public PluginHttpResponse create(PluginHttpRequest r) { return HttpSupport.guard(() -> PluginHttpResponse.ok(service.create(r.body()))); }
    @PluginHttpEndpoint(method="POST",path="/admin/lotteries/{id}/draw",permission=WebsiteContentPlugin.MANAGE)
    public PluginHttpResponse draw(PluginHttpRequest r) { return HttpSupport.guard(() -> PluginHttpResponse.ok(service.draw(id(r)))); }
    @PluginHttpEndpoint(method="GET",path="/me/lotteries/{id}/eligibility",permission="plugin:registration-provision:use")
    public PluginHttpResponse eligibility(PluginHttpRequest r) { return participate(r,false); }
    @PluginHttpEndpoint(method="POST",path="/me/lotteries/{id}/enter",permission="plugin:registration-provision:use")
    public PluginHttpResponse enter(PluginHttpRequest r) { return participate(r,true); }
    private PluginHttpResponse participate(PluginHttpRequest r,boolean submit) {
        return HttpSupport.guard(() -> {
            if(r.principal()==null || r.principal().userId()==null) throw new ContentException(401,"LOGIN","请先登录官网账号");
            var result=service.participate(id(r),String.valueOf(r.principal().userId()),header(r,"X-Lottery-Address"),header(r,"X-Lottery-Gateway"),submit);
            if(submit && !result.joined()) throw new ContentException(409,"INELIGIBLE",result.reason());
            return PluginHttpResponse.ok(result);
        });
    }
    private static String id(PluginHttpRequest r) {
        var fields=r.path().split("/lotteries/",2);
        if(fields.length!=2) throw new ContentException(400,"INVALID","活动编号无效");
        String id=fields[1].split("/",2)[0];
        if(!id.matches("[0-9a-f-]{36}")) throw new ContentException(400,"INVALID","活动编号无效");
        return id;
    }
    private static String header(PluginHttpRequest r,String name) {
        return r.headers().entrySet().stream().filter(e -> name.equalsIgnoreCase(e.getKey()) && e.getValue().size()==1)
                .map(e -> e.getValue().getFirst()).findFirst().orElse("");
    }

    @PluginHttpEndpoint(method="POST",path="/bridge/lottery/claim")
    public PluginHttpResponse claim(PluginHttpRequest r) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.claimDelivery(header(r,"X-Lottery-Delivery"))));
    }
    @PluginHttpEndpoint(method="POST",path="/bridge/lottery/report")
    public PluginHttpResponse report(PluginHttpRequest r) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.reportDelivery(header(r,"X-Lottery-Delivery"),r.body())));
    }
}

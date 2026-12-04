package online.yudream.base.plugin.rewarddelivery.application;

import online.yudream.base.plugin.rewarddelivery.api.RewardDeliveryApi;
import online.yudream.base.plugin.rewarddelivery.infrastructure.RewardRepository;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.wallet.api.PluginWalletChangeRequest;
import online.yudream.base.plugin.wallet.api.PluginWalletService;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

public final class RewardService implements RewardDeliveryApi {
    /** 钱包插件代码（plugin.yml name），不是 artifactId 里的 wallet。 */
    static final String WALLET_PLUGIN = "yudream-wallet";
    private final PluginContext context; private final RewardRepository repository;
    public RewardService(PluginContext context, RewardRepository repository){this.context=context;this.repository=repository;}
    @Override public synchronized Map<String,Object> submit(RewardEvent event){
        if(event==null||event.eventId()==null||!event.eventId().matches("[A-Za-z0-9._:-]{1,128}")) throw new IllegalArgumentException("eventId 无效");
        if(event.userId()==null||!event.userId().matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException("userId 无效");
        if(event.amount()==null||event.amount().signum()<=0||event.amount().scale()>2) throw new IllegalArgumentException("奖励金额无效");
        var existing=repository.find(event.eventId()); if(existing.isPresent()) return existing.get();
        Map<String,Object> doc=new LinkedHashMap<>(); doc.put("eventId",event.eventId()); doc.put("source",clean(event.source())); doc.put("userId",event.userId()); doc.put("assetCode",clean(event.assetCode())); doc.put("amount",event.amount()); doc.put("ruleId",clean(event.ruleId())); doc.put("payload",event.payload()==null?Map.of():event.payload()); doc.put("status","PENDING"); doc.put("createdAt",System.currentTimeMillis());
        PluginWalletService wallet=context.service(WALLET_PLUGIN,PluginWalletService.class).orElse(null);
        if(wallet!=null){ try{var tx=wallet.credit(new PluginWalletChangeRequest(event.userId(),event.assetCode(),event.amount(),"reward:"+event.eventId(),"奖励："+event.source())); doc.put("status","GRANTED"); doc.put("transactionId",tx.id());}catch(RuntimeException e){doc.put("status","PENDING");doc.put("error",clean(e.getMessage()));} }
        else doc.put("status","PENDING");
        repository.save(event.eventId(),doc); return doc;
    }
    private static String clean(String value){String x=value==null?"":value.trim();return x.length()>200?x.substring(0,200):x;}
}

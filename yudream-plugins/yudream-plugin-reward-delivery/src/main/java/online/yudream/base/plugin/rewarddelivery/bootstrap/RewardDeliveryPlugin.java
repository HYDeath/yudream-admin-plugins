package online.yudream.base.plugin.rewarddelivery.bootstrap;
import online.yudream.base.plugin.rewarddelivery.api.RewardDeliveryApi;
import online.yudream.base.plugin.rewarddelivery.application.*;
import online.yudream.base.plugin.rewarddelivery.infrastructure.*;
import online.yudream.base.plugin.rewarddelivery.interfaces.*;
import online.yudream.base.plugin.spi.annotation.*;
import online.yudream.base.plugin.spi.core.*;
@PluginSpec(code=RewardDeliveryPlugin.CODE,name="奖励发放",version=RewardDeliveryPlugin.VERSION,description="统一奖励事件、幂等结算、钱包与待发审计")
@PluginPermissions({@PluginPermission(code=RewardDeliveryPlugin.SUBMIT_PERMISSION,name="提交奖励事件",module="奖励发放",description="提交本人可归属的奖励事件"),@PluginPermission(code=RewardDeliveryPlugin.MANAGE_PERMISSION,name="管理奖励发放",module="奖励发放",description="查看和处理奖励待发记录")})
public final class RewardDeliveryPlugin implements YuDreamPlugin { public static final String CODE="reward-delivery",VERSION="0.3.0",SUBMIT_PERMISSION="plugin:reward-delivery:submit",MANAGE_PERMISSION="plugin:reward-delivery:manage"; public void onEnable(PluginContext context){RewardService s=new RewardService(context,new RewardRepository(context.documents()));context.exposeService(RewardDeliveryApi.class,s);context.registerHttpController(new RewardController(s));
 GameRewardRepository games=new GameRewardRepository(context.documents()); GameKits kits=new GameKits(games); BridgeAccess access=new BridgeAccess();
 context.registerHttpController(new GameRewardController(new GameRewardService(context,games,kits,access),kits,access));}}

package online.yudream.base.plugin.rewarddelivery.interfaces;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.rewarddelivery.api.RewardDeliveryApi;
import online.yudream.base.plugin.rewarddelivery.application.RewardService;
import online.yudream.base.plugin.rewarddelivery.bootstrap.RewardDeliveryPlugin;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import java.math.BigDecimal;
import java.util.Map;
public final class RewardController { private final RewardService service; private final ObjectMapper mapper=new ObjectMapper(); public RewardController(RewardService service){this.service=service;}
 @PluginHttpEndpoint(method="POST",path="/events",permission=RewardDeliveryPlugin.SUBMIT_PERMISSION,wrapResult=false) public PluginHttpResponse submit(PluginHttpRequest request){try{Map<String,Object> b=mapper.readValue(request.body(),new TypeReference<>(){}); String userId=userId(request); if(b.get("userId")!=null&&!userId.equals(String.valueOf(b.get("userId")))) return PluginHttpResponse.rawJson(403,Map.of("error","user_scope")); var event=new RewardDeliveryApi.RewardEvent(String.valueOf(b.getOrDefault("eventId","")),String.valueOf(b.getOrDefault("source","")),userId,String.valueOf(b.getOrDefault("assetCode","")),new BigDecimal(String.valueOf(b.getOrDefault("amount","0"))),String.valueOf(b.getOrDefault("ruleId","")),b); return PluginHttpResponse.rawJson(200,service.submit(event));}catch(Exception e){return PluginHttpResponse.rawJson(400,Map.of("error","reward_failed","message",e.getMessage()));}}
 private static String userId(PluginHttpRequest r){PluginPrincipal p=r.principal();if(p==null||p.userId()==null)throw new IllegalStateException("请先登录");return String.valueOf(p.userId());}
}

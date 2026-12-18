package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ProvisionSettings {
    private final PluginDocumentStore documents;
    public ProvisionSettings(PluginDocumentStore documents) { this.documents = documents; }
    private Map<String,Object> raw() { return documents.findById("provision_settings","global").orElse(Map.of()); }
    public boolean enabled(){ return bool("enabled",true); }
    public boolean requireReviewApproved(){ return bool("requireReviewApproved",true); }
    public boolean autoCreateSkinProfile(){ return bool("autoCreateSkinProfile",true); }
    public boolean blockRiskReview(){ return bool("blockRiskReview",true); }
    /** 首次开通主号前必须先关联 QQ 群身份。 */
    public boolean requireQqLink(){ return bool("requireQqLink",true); }
    public boolean autoWhitelist(){ return bool("autoWhitelist",false); }
    public boolean autoReward(){ return bool("autoReward",false); }
    /** 进服地址 / 说明：只返回给已开通且准入的玩家（未通过考核前不暴露服务器地址）。 */
    public String serverAddress(){ return text("serverAddress"); }
    public String serverNote(){ return text("serverNote"); }
    private String text(String key){ Object value=raw().get(key); return value==null?"":String.valueOf(value).trim(); }
    public List<String> serverIds(){ Object value=raw().get("serverIds"); return value instanceof List<?> list ? list.stream().map(String::valueOf).filter(v->!v.isBlank()).toList() : List.of(); }
    public Map<String,Object> effective(){ Map<String,Object> value=new LinkedHashMap<>(); value.put("enabled",enabled()); value.put("requireReviewApproved",requireReviewApproved()); value.put("autoCreateSkinProfile",autoCreateSkinProfile()); value.put("blockRiskReview",blockRiskReview()); value.put("requireQqLink",requireQqLink()); value.put("autoWhitelist",autoWhitelist()); value.put("autoReward",autoReward()); value.put("serverIds",serverIds()); value.put("serverAddress",serverAddress()); value.put("serverNote",serverNote()); return value; }
    public Map<String,Object> update(Map<String,Object> patch){ if(patch==null||patch.isEmpty()) throw new IllegalArgumentException("没有需要保存的设置项"); Map<String,Object> next=new LinkedHashMap<>(raw()); for(String key:patch.keySet()) if(!List.of("enabled","requireReviewApproved","autoCreateSkinProfile","blockRiskReview","requireQqLink","autoWhitelist","autoReward","serverIds","serverAddress","serverNote").contains(key)) throw new IllegalArgumentException("未知设置项："+key); for(String key:List.of("enabled","requireReviewApproved","autoCreateSkinProfile","blockRiskReview","requireQqLink","autoWhitelist","autoReward")) if(patch.containsKey(key)&&!(patch.get(key) instanceof Boolean)) throw new IllegalArgumentException(key+" 必须是布尔值"); if(patch.containsKey("serverIds")){ if(!(patch.get("serverIds") instanceof List<?>)) throw new IllegalArgumentException("serverIds 必须是数组"); next.put("serverIds",((List<?>)patch.get("serverIds")).stream().map(String::valueOf).filter(v->v.length()<=128).toList()); } for(String key:List.of("serverAddress","serverNote")) if(patch.containsKey(key)&&(!(patch.get(key) instanceof String text)||text.length()>200)) throw new IllegalArgumentException(key+" 必须是 200 字以内的文本"); next.putAll(patch); documents.save("provision_settings","global",next); return effective(); }
    /** Plain Map so the host wraps it as {code:200,data}; the admin client rejects unwrapped bodies. */
    @SuppressWarnings("unchecked")
    public Map<String,Object> schema(){ try(var in=getClass().getResourceAsStream("/settings-schema.json")){ if(in==null) throw new IllegalStateException("缺少 settings-schema.json"); return new com.fasterxml.jackson.databind.ObjectMapper().readValue(in, Map.class); }catch(Exception e){throw new IllegalStateException("读取设置失败",e);} }
    private boolean bool(String key, boolean fallback){ Object value=raw().get(key); return value==null?fallback:Boolean.TRUE.equals(value)||Boolean.parseBoolean(String.valueOf(value)); }
}

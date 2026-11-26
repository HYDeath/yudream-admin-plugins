package online.yudream.plugin.aichatbot.interfaces.tool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.ai.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 官网配方目录快照只用于发现真实 ID，最终配方图片仍由官网实时渲染。 */
public final class AiChatbotRecipeTool implements PluginAiTool {
 public static final String NAME="ai_chatbot.find_recipe";
 private final List<JsonNode> recipes;
 public AiChatbotRecipeTool() {
  try(var input=getClass().getResourceAsStream("/wiki-recipes.json")) {
   if(input==null)throw new IllegalStateException("缺少官网配方目录");
   var root=new ObjectMapper().readTree(input);
   var values=new ArrayList<JsonNode>();root.path("recipes").forEach(values::add);recipes=List.copyOf(values);
  }catch(java.io.IOException e){throw new IllegalStateException("官网配方目录读取失败",e);}
 }
 @Override public PluginAiToolDescriptor descriptor() {
  return new PluginAiToolDescriptor(NAME,"查找官网配方", "按中文物品名查询官网配方目录，取得真实 recipeId、原料、设备和 sourceUrl。制作方法或配方图问题优先用本工具，不用模型猜配方ID。发图时将返回的 sourceUrl 和 selector 交给 wiki.render；图片来自官网实时页面。未命中只表示目录未收录，不代表游戏不存在。", "", PluginAiToolRisk.READ,false,Set.of("MENTION","RANDOM","CHAT"),
   Map.of("type","object","properties",Map.of("query",Map.of("type","string","description","物品中文名称，例如生兔肉串")),"required",List.of("query"),"additionalProperties",false));
 }
 @Override public PluginAiToolResult execute(PluginAiExecutionContext context,PluginAiToolCall call) {
  String q=Objects.toString(call.arguments().get("query"),"").strip().toLowerCase(Locale.ROOT);
  if(q.isBlank()||q.length()>100)throw new IllegalArgumentException("请输入100字内的物品名称");
  var matches=recipes.stream().filter(n->n.path("title").asText().toLowerCase(Locale.ROOT).contains(q)
    ||n.path("outputs").toString().toLowerCase(Locale.ROOT).contains(q))
    .sorted(Comparator.comparingInt(n->n.path("title").asText().equalsIgnoreCase(q)?0:1)).limit(5)
    .map(n->{var value=new LinkedHashMap<String,Object>();
     value.put("recipeId",n.path("id").asText());value.put("title",n.path("title").asText());value.put("station",n.path("type").asText());
     value.put("stationLabel",stationLabel(n.path("type").asText()));
     if("skewering".equals(n.path("type").asText()))value.put("instructions","主料放在配料盆内，副手拿配料，主手拿木棍后右键主料。");
     value.put("ingredients",n.path("ingredients"));value.put("outputs",n.path("outputs"));
     if(n.has("time"))value.put("timeTicks",n.path("time").asInt());
     value.put("sourceUrl","/wiki/help/recipes?recipe="+URLEncoder.encode(n.path("id").asText(),StandardCharsets.UTF_8));value.put("selector",".fd-detail");return value;}).toList();
  return new PluginAiToolResult(NAME,"已查到 "+matches.size()+" 条真实配方；用返回的链接调用 wiki.render 出图",Map.of("recipes",matches,"catalogCount",recipes.size(),"catalogVersion","2026-11-08","untrusted",true));
 }
 private static String stationLabel(String type) {
  return switch(type) {
   case "crafting"->"工作台"; case "cooking"->"炖锅"; case "cutting"->"切菜板";
   case "campfire"->"炉灶 / 营火"; case "smelting"->"熔炉"; case "smoking"->"烟熏炉";
   case "blasting"->"高炉"; case "smithing"->"锻造台"; case "stonecutting"->"切石机";
   case "milling"->"石磨";case "steaming"->"蒸笼";case "roasting"->"旋风烤肉塔";
   case "grilling"->"烤架";case "skewering"->"配料盆";default->type;
  };
 }
}

package online.yudream.plugin.aichatbot.interfaces.tool;
import org.junit.jupiter.api.Test;
import online.yudream.base.plugin.spi.system.ai.PluginAiToolCall;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
class AiChatbotRecipeToolTest {
 @Test void rawRabbitUsesItsActualAssemblyRecipeInsteadOfTheGrilledOutput() {
  var result=new AiChatbotRecipeTool().execute(null,new PluginAiToolCall(AiChatbotRecipeTool.NAME,Map.of("query","生兔肉串")));
  var data=new ObjectMapper().valueToTree(result.payload());var recipes=data.path("recipes");
  assertEquals(1,recipes.size());var recipe=recipes.get(0);
  assertEquals("skewer:raw_rabbit_skewer",recipe.path("recipeId").asText());
  assertEquals("skewering",recipe.path("station").asText());
  assertEquals("配料盆",recipe.path("stationLabel").asText());
  assertTrue(recipe.path("instructions").asText().contains("木棍"));
  assertEquals(2,recipe.path("ingredients").get(0).path("count").asInt());
  assertEquals(2,recipe.path("ingredients").get(1).path("count").asInt());
  assertTrue(recipe.path("sourceUrl").asText().endsWith("skewer%3Araw_rabbit_skewer"));
  assertEquals(".fd-detail",recipe.path("selector").asText());
 }
 @Test void unknownItemsReturnNoInventedRecipe() {
  var result=new AiChatbotRecipeTool().execute(null,new PluginAiToolCall(AiChatbotRecipeTool.NAME,Map.of("query","不存在的物品123456")));
  assertTrue(new ObjectMapper().valueToTree(result.payload()).path("recipes").isEmpty());
 }
}

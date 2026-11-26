package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatMessage;

import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** 确定性的重复保护；语义上是否重复还由接话模型结合原始时间线判断。 */
final class AiChatbotReplyDeduplicator {
    private static final ObjectMapper JSON = new ObjectMapper();

    static List<String> filter(List<String> messages, List<PluginAiChatMessage> history, boolean automatic) {
        var recent = new HashSet<String>();
        if (automatic) {
            int own = 0;
            for (int i = history.size() - 1; i >= 0 && own < 8; i--) {
                var row = history.get(i);
                if (!"assistant".equals(row.role())) continue;
                own++;
                try {
                    var value = JSON.readTree(row.content());
                    String time = value.path("time").asText("");
                    if (!time.isBlank() && Instant.parse(time).isBefore(Instant.now().minusSeconds(600))) continue;
                    String normalized = normalize(value.path("content").asText(""));
                    if (normalized.codePointCount(0, normalized.length()) >= 8) recent.add(normalized);
                } catch (Exception ignored) { /* 旧纯文本没有时间，不能永久阻止以后重新回答。 */ }
            }
        }
        var seen = new HashSet<String>();
        var result = new ArrayList<String>();
        for (String message : messages) {
            String key = normalize(message);
            if (!key.isBlank() && (!seen.add(key) || recent.contains(key))) continue;
            result.add(message);
        }
        return List.copyOf(result);
    }

    private static String normalize(String text) {
        var result = new StringBuilder();
        Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).codePoints()
                .filter(code -> Character.isLetterOrDigit(code) || Character.getType(code) == Character.OTHER_SYMBOL)
                .forEach(result::appendCodePoint);
        return result.toString();
    }
}

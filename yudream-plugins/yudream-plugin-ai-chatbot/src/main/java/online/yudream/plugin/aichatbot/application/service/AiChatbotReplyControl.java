package online.yudream.plugin.aichatbot.application.service;

import java.text.Normalizer;
import java.util.regex.Pattern;

/** 仅把完整的控制输出视为静默，正文中解释占位符时仍正常回复。 */
final class AiChatbotReplyControl {
    private static final String TOKEN = "(?:NO[\\s_-]*(?:REPLY|RESPONSE|OUTPUT)|SKIP[\\s_-]*(?:REPLY|RESPONSE)|DO[\\s_-]*NOT[\\s_-]*REPLY|SILENT|SILENCE)";
    private static final String DELIMITED = "(?:" + TOKEN + "|不回复|无需回复|保持沉默)";
    private static final Pattern SILENT = Pattern.compile("(?:\\s*(?:\\[\\[\\s*" + DELIMITED + "\\s*\\]\\]|\\[\\s*" + DELIMITED
            + "\\s*\\]|<\\s*" + TOKEN + "\\s*/?>|\\(\\s*" + TOKEN + "\\s*\\)|" + TOKEN + "))+\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern FENCE = Pattern.compile("\\A```(?:text|txt|plaintext|markdown)?\\h*\\R([\\s\\S]*?)\\R?```\\z", Pattern.CASE_INSENSITIVE);

    private AiChatbotReplyControl() { }

    static boolean silent(String content) {
        if (content == null || content.isBlank()) return false;
        String text = Normalizer.normalize(content, Normalizer.Form.NFKC).replaceAll("[\\u200B\\uFEFF\\u2060]", "").strip();
        for (int i = 0; i < 5; i++) {
            String previous = text;
            var fence = FENCE.matcher(text);
            if (fence.matches()) text = fence.group(1).strip();
            for (String[] pair : new String[][]{{"**", "**"}, {"__", "__"}, {"~~", "~~"}, {"`", "`"},
                    {"\"", "\""}, {"'", "'"}, {"“", "”"}, {"「", "」"}, {"『", "』"}}) {
                if (text.length() > pair[0].length() + pair[1].length() && text.startsWith(pair[0]) && text.endsWith(pair[1]))
                    text = text.substring(pair[0].length(), text.length() - pair[1].length()).strip();
            }
            if (text.equals(previous)) break;
        }
        return SILENT.matcher(text).matches();
    }
}

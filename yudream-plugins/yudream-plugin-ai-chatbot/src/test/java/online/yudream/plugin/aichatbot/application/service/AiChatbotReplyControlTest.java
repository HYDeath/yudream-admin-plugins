package online.yudream.plugin.aichatbot.application.service;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotReplyControlTest {
    @Test void acceptsWholeControlMessagesWithCommonSeparatorsAndFormatting() {
        for (String value : List.of("[[NO_REPLY]]", "[[no-reply]]", " \n[[ No Reply ]]\r\n", "[NO_RESPONSE]", "NO_REPLY",
                "[[SKIP_REPLY]]", "[[NO_OUTPUT]]", "[[DO_NOT_REPLY]]", "[SILENT]", "<no_reply/>", "(no-reply)",
                "`[[NO_REPLY]]`", "**[[NO_REPLY]]**", "__NO_REPLY__", "“[[NO_REPLY]]”", "\"[[NO_REPLY]]\"",
                "```text\n[[NO_REPLY]]\n```", "```\r\n[[no_reply]]\r\n```", "[[NO_REPLY]]\n[[SILENT]]",
                "［［ＮＯ＿ＲＥＰＬＹ］］", "\uFEFF[[NO_REPLY]]\u200B", "[[不回复]]", "[保持沉默]")) {
            assertTrue(AiChatbotReplyControl.silent(value), value);
        }
    }

    @Test void preservesRealAnswersAndEmptyOutputErrorHandling() {
        assertFalse(AiChatbotReplyControl.silent(null));
        for (String value : List.of("", "  \n", "请输出 [[NO_REPLY]] 来保持沉默。", "代码中的 NO_REPLY 是一个常量。",
                "[[NO_REPLY]] 是什么？", "[[NO_REPLY]]\n这是一段实际回答", "None", "null", "不回复", "[[chat-image:sticker:one]]",
                "```java\nString action = \"NO_REPLY\";\n```", "[[NO_REPLY_EXTRA]]")) {
            assertFalse(AiChatbotReplyControl.silent(value), value);
        }
    }
}

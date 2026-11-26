package online.yudream.plugin.aichatbot.application.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiChatbotReplyToneTest {
    @Test
    void dropsSelfDeprecatingDisclaimerAndKeepsUsefulCommand() {
        assertEquals("进服后先用 /spawn 回主城，/rtp 去野外开荒，/sethome 和 /home 安家。",
                AiChatbotReplyTone.clean("进服后先用 /spawn 回主城，/rtp 去野外开荒，/sethome 和 /home 安家。具体指令以群公告和 Wiki 的「新手入门」页为准，别照我记的写。"));
    }

    @Test
    void keepsNormalSentenceWithNoDoubt() {
        assertEquals("配置这边：CPU 是线程撕裂者 9995WX，存储 16T + 2T + 2T 企业级 U.2。",
                AiChatbotReplyTone.clean("配置这边：CPU 是线程撕裂者 9995WX，存储 16T + 2T + 2T 企业级 U.2。"));
    }

    @Test
    void dropsMessageThatIsOnlyDisclaimer() {
        assertEquals(List.of(), AiChatbotReplyTone.clean(List.of("具体指令以群公告为准，别照我记的写。")));
        assertEquals(List.of("先看官网的新手入门页。"), AiChatbotReplyTone.clean(List.of("我不太确定，先看官网的新手入门页。")));
    }
}

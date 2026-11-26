package online.yudream.plugin.aichatbot.application.service;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotChatModeServiceTest {
    @Test void unboundMembersCanSelectAndModesStayWithinTheirConnectionAndGroup() {
        var modes = new AiChatbotChatModeService(new ChatbotTestSupport.Documents());
        modes.selectPlayer("c", "g", "member-open", "角色扮演");
        assertEquals("ROLEPLAY", modes.effectiveForPlayer("c", "g", "member-open", null));
        assertEquals("AUTO", modes.effectiveForPlayer("c", "other", "member-open", null));
        assertEquals("AUTO", modes.effectiveForPlayer("other", "g", "member-open", null));
        assertEquals("AUTO", modes.effectiveForPlayer("c", "g", "another-member", null));
        modes.selectPlayer("c", "g", "member-open", "PRIVATE");
        assertEquals("PRIVATE", modes.effectiveForPlayer("c", "g", "member-open", 12L));
        modes.selectPlayer("c", "g", "member-open", "AUTO");
        assertEquals("AUTO", modes.effectiveForPlayer("c", "g", "member-open", null));
    }
    @Test void legacySelectionsStillApplyUntilTheMemberChoosesAMode() {
        var modes = new AiChatbotChatModeService(new ChatbotTestSupport.Documents());
        modes.select("c", "g", 12L, "PRIVATE");
        assertEquals("PRIVATE", modes.effectiveForPlayer("c", "g", "member", 12L));
        modes.selectPlayer("c", "g", "member", "GROUP");
        assertEquals("GROUP", modes.effectiveForPlayer("c", "g", "member", 12L));
    }
}

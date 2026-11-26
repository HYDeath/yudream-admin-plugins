package online.yudream.plugin.aichatbot.application.service;

import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotKnowledgeServiceTest {
    private final ChatbotTestSupport.Documents documents = new ChatbotTestSupport.Documents();
    private final AiChatbotKnowledgeService service = new AiChatbotKnowledgeService(documents);
    private Save draft(String connection, String group, String subject, String content) {
        return new Save("", connection, group, subject, "THING", List.of("土豆"), "维护者", content, "群友小白", "游戏服", "ACTIVE", false, 0);
    }
    private boolean auto(String content) {
        return service.remember("c", "g", "游戏服务器", "THING", List.of("土豆"), "维护者", content, "群友小白", "游戏服", "CHAT", List.of(new Evidence("m", "未绑定的QQ", "土豆由小白维护", "", 1)), .9, false);
    }
    @Test void savedGroupSettingsSurviveDocumentMetadataAndRestartWithinTheirScope() {
        var expected = new GroupSettings("c", "g", false, false, 15, 20, 5);
        assertEquals(GroupSettings.defaults("c", "g"), service.settings("c", "g"));
        assertEquals(expected, service.settings(expected));
        var persisted = documents.findById("knowledge-settings", AiChatbotKnowledgeService.groupKey("c", "g")).orElseThrow();
        assertEquals(AiChatbotKnowledgeService.groupKey("c", "g"), persisted.get("id"));
        assertEquals(expected, service.settings("c", "g"));
        var restarted = new AiChatbotKnowledgeService(documents);
        assertEquals(expected, restarted.settings("c", "g"));
        assertEquals(GroupSettings.defaults("c", "other"), restarted.settings("c", "other"));
        assertTrue(restarted.search("c", "g", "任意内容", 5).isEmpty());
        assertEquals(AiChatbotKnowledgeService.groupKey("c", "g"), persisted.get("id"));
    }
    @Test void aliasesRelationsAndScopesWorkWithoutAnySystemEntity() {
        service.save(draft("c", "g", "游戏服务器", "由群友小白维护"), "admin");
        service.save(new Save("", "c", "g", "群友小白", "PERSON", List.of(), "爱好", "喜欢建筑", "", "", "ACTIVE", false, 0), "admin");
        service.save(draft("c", "another-group", "游戏服务器", "另一个群的私有含义"), "admin");
        service.save(draft("other-connection", "g", "游戏服务器", "另一个连接的私有含义"), "admin");
        service.save(draft("", "", "公共术语", "大家都能检索的公共解释"), "admin");
        var hits = service.search("c", "g", "土豆是谁维护的", 20);
        assertTrue(hits.stream().anyMatch(e -> e.subject().equals("群友小白")));
        assertTrue(hits.stream().anyMatch(e -> e.subject().equals("公共术语")));
        assertFalse(hits.stream().anyMatch(e -> e.content().contains("私有含义")));
        assertThrows(IllegalArgumentException.class, () -> service.page("c", "", "", "", "", 1, 20));
        assertNotEquals(AiChatbotKnowledgeService.groupKey("a:b", "c"), AiChatbotKnowledgeService.groupKey("a", "b:c"));
    }
    @Test void manualCorrectionLocksAndDeletionBlocksParaphrasedRelearning() {
        assertTrue(auto("由小白维护"));
        Entry entry = service.page("c", "g", "", "", "", 1, 20).items().getFirst();
        var corrected = service.save(new Save(entry.id(), "c", "g", entry.subject(), entry.kind(), entry.aliases(), entry.relation(), "由小黑维护", "小黑", entry.context(), "ACTIVE", true, entry.revision()), "42");
        assertFalse(auto("由小白维护"));
        assertFalse(auto("小白负责维护"));
        assertEquals("由小黑维护", service.search("c", "g", "土豆", 5).getFirst().content());
        assertThrows(IllegalArgumentException.class, () -> service.delete(corrected.id(), 1, true));
        service.delete(corrected.id(), corrected.revision(), true);
        assertFalse(auto("小白负责维护"));
        assertEquals(0, service.page("c", "g", "", "", "", 1, 20).total());
        service.save(draft("c", "g", "游戏服务器", "管理员重新添加"), "42");
        assertEquals(1, service.page("c", "g", "", "", "", 1, 20).total());
    }
    @Test void conflictsAndObservationsAreStoredButNeverUsedForAnswers() {
        auto("由小白维护"); auto("由小黑维护");
        service.remember("c", "g", "网络梗甲", "MEME", List.of(), "含义", "仅有一条证据", "", "", "CHAT", List.of(new Evidence("x", "qq", "原文", "", 1)), .5, true);
        assertEquals(1, service.page("c", "g", "", "", "CONFLICT", 1, 20).total());
        assertEquals(1, service.page("c", "g", "", "", "PENDING", 1, 20).total());
        assertTrue(service.search("c", "g", "土豆网络梗甲", 20).stream().allMatch(e -> e.status().equals("ACTIVE")));
    }
    @Test void strongerEvidencePromotesOnlyUnreviewedPendingFactsAndPreservesIdentity() {
        var evidence = List.of(new Evidence("first", "来源", "土豆由小白维护", "", 1));
        service.remember("c", "g", "游戏服务器", "THING", List.of("土豆"), "维护者", "由小白维护", "群友小白", "游戏服", "CHAT", evidence, .7, false);
        Entry pending = service.page("c", "g", "", "", "", 1, 20).items().getFirst();
        assertEquals("PENDING", pending.status());
        assertTrue(auto("由小白维护"));
        Entry active = service.get(pending.id());
        assertEquals("ACTIVE", active.status()); assertEquals(2, active.evidence().size());
        assertEquals(.9, active.confidence()); assertEquals(pending.revision() + 1, active.revision());
        assertEquals(1, service.search("c", "g", "土豆", 5).size());
    }
    @Test void manualPendingDecisionsAndLockedFactsAreNotAutomaticallyPromoted() {
        service.remember("c", "g", "游戏服务器", "THING", List.of("土豆"), "维护者", "由小白维护", "群友小白", "游戏服", "CHAT", List.of(new Evidence("m", "来源", "原文", "", 1)), .7, false);
        Entry entry = service.page("c", "g", "", "", "", 1, 20).items().getFirst();
        Entry reviewed = service.save(new Save(entry.id(), "c", "g", entry.subject(), entry.kind(), entry.aliases(), entry.relation(), entry.content(), entry.relatedSubject(), entry.context(), "PENDING", false, entry.revision()), "42");
        assertFalse(auto("由小白维护")); assertEquals("PENDING", service.get(entry.id()).status());
        assertEquals("42", service.get(entry.id()).updatedBy());
        Entry current = service.get(entry.id());
        service.save(new Save(current.id(), "c", "g", current.subject(), current.kind(), current.aliases(), current.relation(), current.content(), current.relatedSubject(), current.context(), "PENDING", true, current.revision()), "42");
        assertFalse(auto("由小白维护")); assertEquals("PENDING", service.get(reviewed.id()).status());
    }
    @Test void confirmingAConflictRetiresThePreviousAnswerAndKeepsItsEvidenceAndRevisionHistory() {
        auto("由小白维护"); auto("由小黑维护");
        Entry previous = service.page("c", "g", "", "", "ACTIVE", 1, 20).items().getFirst();
        Entry conflict = service.page("c", "g", "", "", "CONFLICT", 1, 20).items().getFirst();
        Entry confirmed = service.save(new Save(conflict.id(), "c", "g", conflict.subject(), conflict.kind(), conflict.aliases(), conflict.relation(), conflict.content(), conflict.relatedSubject(), conflict.context(), "ACTIVE", true, conflict.revision()), "42");
        assertEquals("ACTIVE", confirmed.status()); assertTrue(confirmed.locked());
        Entry retired = service.get(previous.id());
        assertEquals("CONFLICT", retired.status()); assertEquals(previous.evidence(), retired.evidence());
        assertEquals(previous.revision() + 1, retired.revision()); assertEquals("42", retired.updatedBy());
        assertEquals(List.of(confirmed.id()), service.search("c", "g", "土豆", 5).stream().map(Entry::id).toList());
        assertThrows(IllegalArgumentException.class, () -> service.delete(previous.id(), previous.revision(), true));
        assertFalse(auto("由小白维护"));
    }
    @Test void competingClaimsPreventAutomaticPromotionOfPendingFacts() {
        service.remember("c", "g", "游戏服务器", "THING", List.of("土豆"), "维护者", "由小白维护", "群友小白", "游戏服", "CHAT", List.of(new Evidence("m", "来源", "原文", "", 1)), .7, false);
        auto("由小黑维护");
        assertFalse(auto("由小白维护"));
        assertEquals(1, service.page("c", "g", "", "", "PENDING", 1, 20).total());
        assertTrue(service.search("c", "g", "土豆", 5).isEmpty());
    }
    @Test void paginationAndDisabledScopeRemainConsistent() {
        for (int i = 0; i < 225; i++) service.save(draft("c", "g", "对象" + i, "知识" + i), "admin");
        assertEquals(225, service.page("c", "g", "", "", "", 12, 20).total());
        assertEquals(5, service.page("c", "g", "", "", "", 12, 20).items().size());
        service.settings(new GroupSettings("c", "g", false, true, 10, 40, 8));
        assertTrue(service.search("c", "g", "土豆", 5).isEmpty()); assertFalse(auto("由小白维护"));
    }
}

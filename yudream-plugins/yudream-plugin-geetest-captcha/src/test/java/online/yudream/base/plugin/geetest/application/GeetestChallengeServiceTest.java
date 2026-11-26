package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.geetest.domain.GeetestTicket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 离线降级：本地挑战（proof-of-work）+ 一次性消费。 */
class GeetestChallengeServiceTest {

    private MemoryDocumentStore documents;
    private GeetestChallengeService challenges;
    private String subjectKey;

    @BeforeEach
    void setUp() {
        documents = new MemoryDocumentStore();
        challenges = new GeetestChallengeService(documents);
        subjectKey = GeetestTicket.subjectKey("alice", "alice@example.com");
    }

    @Test
    void validProofPassesAndConsumesChallenge() {
        GeetestChallengeService.Challenge challenge = challenges.issue(subjectKey, 3);
        String nonce = findNonce(challenge.prefix(), challenge.difficulty());

        assertTrue(challenges.solve(challenge.challengeId(), subjectKey, nonce).isEmpty());
        // 同一挑战不可复用
        Optional<String> replay = challenges.solve(challenge.challengeId(), subjectKey, nonce);
        assertTrue(replay.isPresent());
        assertTrue(replay.get().contains("已被使用"));
    }

    @Test
    void wrongNonceIsRejected() {
        GeetestChallengeService.Challenge challenge = challenges.issue(subjectKey, 4);
        Optional<String> failure = challenges.solve(challenge.challengeId(), subjectKey, "not-a-proof");
        assertTrue(failure.isPresent());
        assertEquals("人机校验未通过", failure.get());
    }

    @Test
    void challengeBoundToSubject() {
        GeetestChallengeService.Challenge challenge = challenges.issue(subjectKey, 3);
        String nonce = findNonce(challenge.prefix(), challenge.difficulty());
        String otherSubject = GeetestTicket.subjectKey("bob", "bob@example.com");

        Optional<String> failure = challenges.solve(challenge.challengeId(), otherSubject, nonce);
        assertTrue(failure.isPresent());
        assertTrue(failure.get().contains("不匹配"));
    }

    @Test
    void unknownChallengeIsRejected() {
        assertTrue(challenges.solve("missing-id", subjectKey, "x").isPresent());
        assertTrue(challenges.solve("", subjectKey, "x").isPresent());
    }

    @Test
    void expiredChallengeIsRejected() {
        GeetestChallengeService.Challenge challenge = challenges.issue(subjectKey, 3);
        documents.findById(GeetestChallengeService.COLLECTION, challenge.challengeId()).ifPresent(doc -> {
            doc.put("expiresAtMillis", System.currentTimeMillis() - 1);
            documents.save(GeetestChallengeService.COLLECTION, challenge.challengeId(), doc);
        });
        String nonce = findNonce(challenge.prefix(), challenge.difficulty());
        Optional<String> failure = challenges.solve(challenge.challengeId(), subjectKey, nonce);
        assertTrue(failure.isPresent());
        assertTrue(failure.get().contains("过期"));
    }

    @Test
    void difficultyIsClamped() {
        assertEquals(GeetestChallengeService.MIN_DIFFICULTY, challenges.issue(subjectKey, 0).difficulty());
        assertEquals(GeetestChallengeService.MAX_DIFFICULTY, challenges.issue(subjectKey, 99).difficulty());
    }

    @Test
    void proofValidRejectsBlankNonce() {
        assertFalse(GeetestChallengeService.proofValid("abcdef", "", 3));
        assertFalse(GeetestChallengeService.proofValid("abcdef", null, 3));
    }

    /** 暴力找一个满足难度的 nonce（测试用，难度上限 6 保证够快）。 */
    static String findNonce(String prefix, int difficulty) {
        for (int i = 0; i < 5_000_000; i++) {
            String candidate = Integer.toString(i);
            if (GeetestChallengeService.proofValid(prefix, candidate, difficulty)) {
                return candidate;
            }
        }
        throw new IllegalStateException("未找到满足难度的 nonce");
    }
}

package online.yudream.plugin.qqrobot.application.service;

import online.yudream.plugin.qqrobot.domain.BindSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BindCodeServiceTest {
    @Test
    void wrongPlayerCannotConsumeCodeAndQqIssuedCodeCanChooseServer() {
        var service = new BindCodeService();
        var code = service.issue("Steve", "", "member", "", online.yudream.plugin.qqrobot.domain.BindSettings.defaults());
        org.junit.jupiter.api.Assertions.assertTrue(service.takeForPlayer(code.code(), "Alex", "survival").isEmpty());
        org.junit.jupiter.api.Assertions.assertTrue(service.peek(code.code()).isPresent());
        org.junit.jupiter.api.Assertions.assertEquals("member", service.takeForPlayer(code.code(), "Steve", "survival").orElseThrow().socialId());
        org.junit.jupiter.api.Assertions.assertTrue(service.takeForPlayer(code.code(), "Steve", "survival").isEmpty());
    }

    @Test
    void codeIsSingleUseAndScopedToPlayerAndServer() {
        BindCodeService service = new BindCodeService();
        BindSettings settings = BindSettings.defaults();
        BindCodeService.PendingCode code = service.issue("Steve", "survival", "10001", "Steve", settings);

        assertEquals(4, code.code().length());
        assertEquals("survival", code.serverId());
        assertTrue(service.take(code.code()).isPresent());
        assertFalse(service.take(code.code()).isPresent());
    }

    @Test
    void issuingForSamePlayerReplacesPreviousCode() {
        BindCodeService service = new BindCodeService();
        BindSettings settings = BindSettings.defaults();
        String first = service.issue("Alex", "survival", "1", "Alex", settings).code();
        String second = service.issue("Alex", "survival", "1", "Alex", settings).code();

        assertFalse(service.peek(first).isPresent());
        assertTrue(service.peek(second).isPresent());
        assertEquals(1, service.pendingCount());
    }

	@Test
	void directionsWrongServerAndWrongPlayerNeverConsumeChallenges() {
		var service = new BindCodeService();
		var settings = BindSettings.defaults();
		var game = service.issue("Steve", "survival", "", "", settings);
		assertTrue(service.takeForPlayer(game.code(), "Steve", "survival").isEmpty());
		assertTrue(service.peek(game.code()).isPresent());
		assertTrue(service.takeFromServer(game.code()).isPresent());
		assertTrue(service.takeFromServer(game.code()).isEmpty());
		var qq = service.issue("Alex", "survival", "member", "", settings);
		assertTrue(service.takeFromServer(qq.code()).isEmpty());
		assertTrue(service.takeForPlayer(qq.code(), "Alex", "creative").isEmpty());
		assertTrue(service.takeForPlayer(qq.code(), "Steve", "survival").isEmpty());
		assertTrue(service.peek(qq.code()).isPresent());
		assertTrue(service.takeForPlayer(qq.code(), "alex", "survival").isPresent());
	}

	@Test
	void exactExpiryAndReplacementOrUnlinkPreventRestoreFromRevivingCodes() {
		var now = new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.parse("2026-11-21T00:00:00Z"));
		var clock = new java.time.Clock() {
			@Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
			@Override public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
			@Override public java.time.Instant instant() { return now.get(); }
		};
		var service = new BindCodeService(clock);
		var first = service.issue("Steve", "survival", "", "", BindSettings.defaults());
		service.take(first.code());
		service.restore(first);
		assertTrue(service.peek(first.code()).isPresent());
		service.take(first.code());
		var replacement = service.issue("Steve", "survival", "", "", BindSettings.defaults());
		service.restore(first);
		assertTrue(service.peek(first.code()).isEmpty());
		assertTrue(service.peek(replacement.code()).isPresent());
		now.set(replacement.expiresAt());
		assertTrue(service.peek(replacement.code()).isEmpty());
		service.restore(replacement);
		assertTrue(service.peek(replacement.code()).isEmpty());
		var revoked = service.issue("Alex", "", "member", "", BindSettings.defaults());
		service.take(revoked.code());
		service.cancelPlayer("alex");
		service.restore(revoked);
		assertTrue(service.peek(revoked.code()).isEmpty());
	}

	@Test
	void sixDigitGameCodesNeverShareSiteCodeNamespace() {
		var document = new java.util.LinkedHashMap<>(BindSettings.defaults().toDocument());
		document.put("codeLength", 6);
		var code = new BindCodeService().issue("Steve", "survival", "", "", BindSettings.fromDocument(document));
		assertTrue(code.code().matches("G\\d{6}"));
	}

    @Test
    void alnumCodesUseConfiguredLength() {
        BindCodeService service = new BindCodeService();
        BindSettings settings = new BindSettings("dual", java.util.List.of(), 2, 5, 8, false,
                true, true, "", "alnum", "绑定", "解绑", "a", "b", "c", "d", "e", java.util.List.of()).normalized();
        String code = service.issue("Notch", "survival", "1", "Notch", settings).code();

        assertEquals(8, code.length());
        assertTrue(code.chars().allMatch(character -> Character.isDigit(character) || Character.isLetter(character)));
    }
}

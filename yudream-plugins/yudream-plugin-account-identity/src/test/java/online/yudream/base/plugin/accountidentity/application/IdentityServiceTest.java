package online.yudream.base.plugin.accountidentity.application;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.accountidentity.infrastructure.IdentityRepository;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentityServiceTest {
    private static class Documents implements PluginDocumentStore {
        private final Map<String, Map<String, Object>> values = new LinkedHashMap<>();
        private boolean casEnabled;
        private boolean failUsedSave;
        private int casCalls;
        private int saves;

        @Override
        public synchronized Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            if (failUsedSave && IdentityRepository.CLAIMS.equals(collection)
                    && "USED".equals(document.get("status"))) {
                failUsedSave = false;
                throw new IllegalStateException("simulated claim write failure");
            }
            saves++;
            Map<String, Object> copy = new LinkedHashMap<>(document);
            copy.put("id", id);
            values.put(collection + ":" + id, copy);
            return new LinkedHashMap<>(copy);
        }

        @Override
        public synchronized Optional<Map<String, Object>> findById(String collection, String id) {
            Map<String, Object> value = values.get(collection + ":" + id);
            return value == null ? Optional.empty() : Optional.of(new LinkedHashMap<>(value));
        }

        @Override
        public synchronized List<Map<String, Object>> findAll(String collection, int page, int size) {
            return values.entrySet().stream()
                    .filter(item -> item.getKey().startsWith(collection + ":"))
                    .map(Map.Entry::getValue)
                    .skip((long) (page - 1) * size)
                    .limit(size)
                    .map(value -> (Map<String, Object>) new LinkedHashMap<>(value))
                    .toList();
        }

        @Override
        public synchronized List<Map<String, Object>> findByField(String collection, String field, Object value,
                                                                    int page, int size) {
            return findAll(collection, 1, Integer.MAX_VALUE).stream()
                    .filter(item -> Objects.equals(item.get(field), value))
                    .skip((long) (page - 1) * size)
                    .limit(size)
                    .toList();
        }

        @Override
        public synchronized long count(String collection) {
            return values.keySet().stream().filter(key -> key.startsWith(collection + ":")).count();
        }

        @Override
        public synchronized boolean updateIfFieldAtMost(String collection, String id, String field, long maximum,
                                                        Map<String, Object> document) {
            casCalls++;
            if (!casEnabled) return false;
            Map<String, Object> existing = values.get(collection + ":" + id);
            if (existing == null || !(existing.get(field) instanceof Number number)
                    || number.longValue() > maximum) {
                return false;
            }
            existing.putAll(document);
            return true;
        }

        @Override
        public synchronized void delete(String collection, String id) {
            values.remove(collection + ":" + id);
        }

        synchronized Map<String, Object> only(String collection) {
            return values.entrySet().stream()
                    .filter(item -> item.getKey().startsWith(collection + ":"))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElseThrow();
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }

        private void advance(Duration duration) {
            current = current.plus(duration);
        }
    }

    @Test
    void existingIdentityCannotMoveToAnotherUser() {
        IdentityService service = service(new Documents());
        service.link("1", "qq", "qq-oauth", "10001", "", "migration");

        assertThrows(IllegalStateException.class,
                () -> service.link("2", "qq", "qq-oauth", "10001", "", "migration"));
        assertEquals("1", service.findUserId("qq", "qq-oauth", "10001").orElseThrow());
    }

    @Test
    void externalIdsRemainCaseSensitiveExceptCanonicalOfflineUuid() {
        IdentityService service = service(new Documents());
        var upper = service.link("1", "qq", "qq-oauth", "AbC-01", "", "qq");
        var lower = service.link("2", "qq", "qq-oauth", "abc-01", "", "qq");

        assertNotEquals(upper.id(), lower.id());
        assertEquals("1", service.findUserId("qq", "qq-oauth", "AbC-01").orElseThrow());
        assertEquals("2", service.findUserId("qq", "qq-oauth", "abc-01").orElseThrow());

        String uppercaseUuid = "550E8400-E29B-41D4-A716-446655440000";
        var offline = service.link("3", "offline-profile", "yglogin", uppercaseUuid, "", "yglogin");
        assertEquals("550e8400-e29b-41d4-a716-446655440000", offline.externalId());
        assertEquals("3", service.findUserId("offline-profile", "yglogin",
                "550e8400-e29b-41d4-a716-446655440000").orElseThrow());
        assertThrows(IllegalArgumentException.class,
                () -> service.link("3", "offline-profile", "yglogin", "not-a-uuid", "", "yglogin"));
    }

    @Test
    void claimExpectedOwnerIsCheckedBeforeSideEffects() {
        Documents documents = new Documents();
        IdentityService service = service(documents);
        var claim = service.issueClaim("7", 600);

        assertThrows(IllegalArgumentException.class,
                () -> service.consumeClaim(claim.code(), "offline-profile", "yglogin",
                        "550e8400-e29b-41d4-a716-446655440000", "Player", "yglogin", "other"));
        assertTrue(service.list("7").isEmpty());
        assertEquals("PENDING", documents.only(IdentityRepository.CLAIMS).get("status"));
    }

    @Test
    void claimRetrySameIdentityIsIdempotentAndDifferentIdentityIsRejected() {
        IdentityService service = service(new Documents());
        var claim = service.issueClaim("7", 600);
        String uuid = "550E8400-E29B-41D4-A716-446655440000";

        var first = service.consumeClaim(claim.code(), "offline-profile", "yglogin", uuid,
                "Player", "yglogin", "7");
        var retry = service.consumeClaim(claim.code(), "offline-profile", "yglogin", uuid.toLowerCase(),
                "Other label", "yglogin", "7");

        assertEquals(first, retry);
        assertThrows(IllegalArgumentException.class,
                () -> service.consumeClaim(claim.code(), "offline-profile", "yglogin",
                        "550e8400-e29b-41d4-a716-446655440001", "Other", "yglogin", "7"));
    }

    @Test
    void claimCannotTakeIdentityOwnedByAnotherUser() {
        Documents documents = new Documents();
        IdentityService service = service(documents);
        service.link("owner-1", "qq", "qq-oauth", "10001", "", "migration");
        var claim = service.issueClaim("owner-2", 600);

        assertThrows(IllegalStateException.class,
                () -> service.consumeClaim(claim.code(), "qq", "qq-oauth", "10001", "", "qq"));
        assertEquals("PENDING", documents.only(IdentityRepository.CLAIMS).get("status"));
        assertTrue(service.list("owner-2").isEmpty());
    }

    @Test
    void claimRetryCompletesAfterLinkSucceededButUsedWriteFailed() {
        Documents documents = new Documents();
        documents.failUsedSave = true;
        IdentityService service = service(documents);
        var claim = service.issueClaim("7", 600);
        String uuid = "550e8400-e29b-41d4-a716-446655440000";

        assertThrows(IllegalStateException.class,
                () -> service.consumeClaim(claim.code(), "offline-profile", "yglogin", uuid,
                        "Player", "yglogin"));
        assertEquals("PROCESSING", documents.only(IdentityRepository.CLAIMS).get("status"));

        var retry = service.consumeClaim(claim.code(), "offline-profile", "yglogin", uuid,
                "Player", "yglogin");
        assertEquals("7", retry.userId());
        assertEquals("USED", documents.only(IdentityRepository.CLAIMS).get("status"));
    }

    @Test
    void claimUsesStorageCasWhenAvailable() {
        Documents documents = new Documents();
        documents.casEnabled = true;
        IdentityService service = service(documents);
        var claim = service.issueClaim("7", 600);

        service.consumeClaim(claim.code(), "offline-profile", "yglogin",
                "550e8400-e29b-41d4-a716-446655440000", "Player", "yglogin");

        assertTrue(documents.casCalls > 0);
        assertEquals("USED", documents.only(IdentityRepository.CLAIMS).get("status"));
    }

    @Test
    void revokedIdentityIsNotReturnedOrResurrected() {
        IdentityService service = service(new Documents());
        var link = service.link("1", "qq", "qq-oauth", "10001", "", "migration");
        service.adminUnlink(link.id(), "admin", "security");

        assertTrue(service.findUserId("qq", "qq-oauth", "10001").isEmpty());
        assertThrows(IllegalStateException.class,
                () -> service.link("1", "qq", "qq-oauth", "10001", "", "retry"));
    }

    @Test
    void claimExpiryUsesInjectedClock() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        IdentityService service = new IdentityService(new IdentityRepository(new Documents()), clock);
        var claim = service.issueClaim("7", 60);
        clock.advance(Duration.ofSeconds(60));

        assertThrows(IllegalArgumentException.class,
                () -> service.consumeClaim(claim.code(), "offline-profile", "yglogin",
                        "550e8400-e29b-41d4-a716-446655440000", "Player", "yglogin"));
    }

    @Test
    void listScansPastFiveHundredLinksAndAdminTotalsFilteredRows() {
        IdentityService service = service(new Documents());
        for (int i = 0; i < 520; i++) {
            service.link("owner-" + i, "qq", "qq-oauth", "id-" + i, "", "migration");
        }
        assertEquals(1, service.list("owner-519").size());

        service.link("target", "qq", "qq-oauth", "special-one", "", "migration");
        service.link("target", "qq", "qq-oauth", "special-two", "", "migration");
        Map<String, Object> page = service.adminPage(2, 1, "special");
        assertEquals(2L, page.get("total"));
        assertEquals(1, ((List<?>) page.get("records")).size());
    }

    @Test
    void claimCodeIsNotStoredAsPlainText() {
        Documents documents = new Documents();
        IdentityService service = service(documents);
        var claim = service.issueClaim("7", 600);

        assertTrue(documents.values.values().stream().noneMatch(item -> item.toString().contains(claim.code())));
    }

    // ---- 正版身份（yudream-skin → 身份桥）----

    private static final String OFFICIAL = "0123456789abcdef0123456789abcdef";

    @Test
    void officialIdentityKeepsUuidAndFollowsRename() {
        IdentityService service = service(new Documents());
        var first = service.upsertOfficial("1001", OFFICIAL, "OldName", "yudream-skin");
        var renamed = service.upsertOfficial("1001", "01234567-89ab-cdef-0123-456789abcdef", "NewName", "yudream-skin");
        assertEquals(first.id(), renamed.id(), "身份主键由官方 UUID 决定，改名不变");
        assertEquals(OFFICIAL, renamed.externalId());
        assertEquals("NewName", renamed.label());
        var resolved = service.resolveOfficial(OFFICIAL).orElseThrow();
        assertEquals("1001", resolved.userId());
        assertEquals("NewName", resolved.label());
        assertEquals("official-minecraft", resolved.type());
        assertEquals("mojang", resolved.provider());
        assertEquals(Optional.of("1001"), service.findUserId("official-minecraft", "mojang", OFFICIAL));
    }

    @Test
    void officialIdentityOfAnotherUserIsAConflict() {
        IdentityService service = service(new Documents());
        service.upsertOfficial("1001", OFFICIAL, "Notch", "yudream-skin");
        assertTrue(service.officialConflict("2002", OFFICIAL).isPresent());
        assertTrue(service.officialConflict("1001", OFFICIAL).isEmpty());
        assertThrows(IllegalStateException.class, () -> service.upsertOfficial("2002", OFFICIAL, "Notch", "yudream-skin"));
    }

    @Test
    void releasedOfficialIdentityStopsResolvingAndCanBeRelinked() {
        IdentityService service = service(new Documents());
        service.upsertOfficial("1001", OFFICIAL, "Notch", "yudream-skin");
        service.releaseOfficial("1001", OFFICIAL);
        assertTrue(service.resolveOfficial(OFFICIAL).isEmpty());
        assertTrue(service.officialConflict("2002", OFFICIAL).isEmpty());
        assertEquals("2002", service.upsertOfficial("2002", OFFICIAL, "Notch", "yudream-skin").userId());
    }

    @Test
    void adminRevokedOfficialIdentityIsNotRestoredAutomatically() {
        IdentityService service = service(new Documents());
        var link = service.upsertOfficial("1001", OFFICIAL, "Notch", "yudream-skin");
        service.adminUnlink(link.id(), "admin", "测试撤销");
        assertThrows(IllegalStateException.class, () -> service.upsertOfficial("1001", OFFICIAL, "Notch", "yudream-skin"));
        assertTrue(service.resolveOfficial(OFFICIAL).isEmpty());
    }

    @Test
    void invalidOfficialUuidIsRejected() {
        IdentityService service = service(new Documents());
        assertThrows(IllegalArgumentException.class, () -> service.upsertOfficial("1001", "not-a-uuid", "Notch", "x"));
    }

    // ---- 正版改名 renameOfficial ----

    @Test
    void renameOfficialUpdatesLabelAndTimeOfOwnActiveLink() {
        Documents documents = new Documents();
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        IdentityService service = new IdentityService(new IdentityRepository(documents), clock);
        service.upsertOfficial("1001", OFFICIAL, "OldName", "yudream-skin");
        var before = documents.only(IdentityRepository.LINKS);
        clock.advance(Duration.ofSeconds(30));

        service.renameOfficial("1001", "01234567-89AB-CDEF-0123-456789ABCDEF", "NewName");

        var after = documents.only(IdentityRepository.LINKS);
        assertEquals("NewName", after.get("label"));
        assertEquals(clock.instant().toEpochMilli(), after.get("updatedAt"));
        var expected = new LinkedHashMap<>(before);
        expected.put("label", "NewName");
        expected.put("updatedAt", after.get("updatedAt"));
        assertEquals(expected, after, "其余字段不变");
    }

    @Test
    void renameOfficialLeavesReleasedRevokedForeignAndMissingLinksAlone() {
        Documents released = new Documents();
        IdentityService service = service(released);
        service.upsertOfficial("1001", OFFICIAL, "OldName", "yudream-skin");
        service.releaseOfficial("1001", OFFICIAL);
        assertRenameWritesNothing(released, service, "1001");

        Documents revoked = new Documents();
        service = service(revoked);
        var link = service.upsertOfficial("1001", OFFICIAL, "OldName", "yudream-skin");
        service.adminUnlink(link.id(), "admin", "测试撤销");
        assertRenameWritesNothing(revoked, service, "1001");

        Documents foreign = new Documents();
        service = service(foreign);
        service.upsertOfficial("1001", OFFICIAL, "OldName", "yudream-skin");
        assertRenameWritesNothing(foreign, service, "2002");

        Documents missing = new Documents();
        service = service(missing);
        service.renameOfficial("1001", OFFICIAL, "NewName");
        assertEquals(0, missing.saves);
        assertTrue(service.resolveOfficial(OFFICIAL).isEmpty());
    }

    @Test
    void renameOfficialWithSameNameDoesNotWrite() {
        Documents documents = new Documents();
        IdentityService service = service(documents);
        service.upsertOfficial("1001", OFFICIAL, "Notch", "yudream-skin");
        int saves = documents.saves;

        service.renameOfficial("1001", OFFICIAL, "Notch");

        assertEquals(saves, documents.saves);
    }

    private static void assertRenameWritesNothing(Documents documents, IdentityService service, String userId) {
        var before = documents.only(IdentityRepository.LINKS);
        int saves = documents.saves;
        service.renameOfficial(userId, OFFICIAL, "NewName");
        assertEquals(saves, documents.saves);
        assertEquals(before, documents.only(IdentityRepository.LINKS));
    }

    private static IdentityService service(Documents documents) {
        return new IdentityService(new IdentityRepository(documents));
    }
}

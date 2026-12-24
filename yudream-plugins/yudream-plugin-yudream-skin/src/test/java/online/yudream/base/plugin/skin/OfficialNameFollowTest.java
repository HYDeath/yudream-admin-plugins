package online.yudream.base.plugin.skin;

import online.yudream.base.plugin.skin.application.service.OfficialBindService;
import online.yudream.base.plugin.skin.application.service.YuDreamSkinAppService;
import online.yudream.base.plugin.skin.domain.aggregate.OfficialBind;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.infrastructure.repository.OfficialBindDocumentRepository;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 正版改名同步 followOfficialNames：不抢名、可互换、只动名字。 */
class OfficialNameFollowTest {

    private static final String A = "a".repeat(32);
    private static final String B = "b".repeat(32);
    private static final String C = "c".repeat(32);
    private static final String D = "d".repeat(32);

    private YuDreamSkinRepository repository;
    private OfficialBindDocumentRepository binds;
    private YuDreamSkinAppService service;

    @BeforeEach
    void setUp() {
        var store = new OfficialBindServiceTest.InMemoryDocuments();
        repository = new YuDreamSkinRepository(store, null);
        binds = new OfficialBindDocumentRepository(store);
        service = new YuDreamSkinAppService(repository, null);
        service.bindOfficialBindService(new OfficialBindService(binds, repository, null, () -> "https://skin.yd.test"));
    }

    private void player(String uuid, String name) {
        repository.savePlayer(new SkinPlayer(uuid, "owner-" + uuid.charAt(0), name, name.toLowerCase(),
                "skin-" + uuid.charAt(0), "cape-" + uuid.charAt(0), 7L, 1L, SkinPlayer.KIND_OFFICIAL, null));
    }

    private String nameOf(String uuid) {
        return repository.findPlayerByUuid(uuid).orElseThrow().name();
    }

    private static Map<String, String> names(String... pairs) {
        Map<String, String> names = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            names.put(pairs[i], pairs[i + 1]);
        }
        return names;
    }

    @Test
    void plainRenameKeepsUuidOwnerAndTextures() {
        player(A, "OldName");

        assertEquals(Set.of(), service.followOfficialNames(names(A, "NewName")));

        SkinPlayer renamed = repository.findPlayerByName("NewName").orElseThrow();
        assertEquals(A, renamed.uuid());
        assertEquals("owner-a", renamed.ownerId());
        assertEquals("skin-a", renamed.skinHash());
        assertEquals("cape-a", renamed.capeHash());
        assertEquals(SkinPlayer.KIND_OFFICIAL, renamed.profileKind());
        assertEquals("newname", renamed.nameLower());
        assertTrue(repository.findPlayerByName("OldName").isEmpty());
    }

    @Test
    void caseOnlyRename() {
        player(A, "notch");

        assertEquals(Set.of(), service.followOfficialNames(names(A, "Notch")));

        assertEquals("Notch", nameOf(A));
    }

    @Test
    void unknownUuidIsIgnored() {
        player(A, "OldName");

        assertEquals(Set.of(), service.followOfficialNames(names(B, "Ghost", A, "NewName")));

        assertTrue(repository.findPlayerByUuid(B).isEmpty());
        assertTrue(repository.findPlayerByName("Ghost").isEmpty());
        assertEquals("NewName", nameOf(A));
    }

    @Test
    void nameUsedByAnotherRoleIsRefused() {
        player(A, "Alpha");
        player(B, "Taken");

        assertEquals(Set.of(A), service.followOfficialNames(names(A, "tAKEN")));

        assertEquals("Alpha", nameOf(A));
        assertEquals("Taken", nameOf(B));
    }

    @Test
    void twoRolesSwapNamesInOneCall() {
        player(A, "Alpha");
        player(B, "Bravo");

        assertEquals(Set.of(), service.followOfficialNames(names(A, "Bravo", B, "Alpha")));

        assertEquals("Bravo", nameOf(A));
        assertEquals("Alpha", nameOf(B));
    }

    @Test
    void blockedEndOfChainHoldsEveryDependentRole() {
        player(A, "Alpha");
        player(B, "Bravo");
        player(C, "Charlie");
        player(D, "Delta");

        // A 要 B 的名字，B 要 C 的，C 要 D 的；D 不让名
        assertEquals(Set.of(A, B, C), service.followOfficialNames(names(A, "Bravo", B, "Charlie", C, "Delta")));

        assertEquals("Alpha", nameOf(A));
        assertEquals("Bravo", nameOf(B));
        assertEquals("Charlie", nameOf(C));
        assertEquals("Delta", nameOf(D));
    }

    @Test
    void invalidNameIsRejectedBeforeAnythingIsSaved() {
        player(A, "Alpha");
        player(B, "Bravo");

        for (String bad : new String[]{"bad name", "", "a".repeat(17), "~tmp", null}) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.followOfficialNames(names(A, "NewName", B, bad)));
        }

        assertEquals("Alpha", nameOf(A));
        assertEquals("Bravo", nameOf(B));
    }

    @Test
    void activeBindSnapshotFollowsAndConflictIsCleared() {
        player(A, "OldName");
        binds.saveBind(new OfficialBind(A, "owner-a", "OldName", OfficialBindService.METHOD_MICROSOFT_OAUTH,
                "xuid-1", true, OfficialBind.STATUS_ACTIVE, 1L, 1L, null));
        binds.saveNameConflict(A, "owner-a", "NewName", "OldName", "名称冲突", 1L);

        service.followOfficialNames(names(A, "NewName"));

        OfficialBind bind = binds.findBindByUuid(A).orElseThrow();
        assertEquals("NewName", bind.officialNameLast());
        assertEquals("xuid-1", bind.xuid());
        assertTrue(bind.msRefreshStored());
        assertEquals(OfficialBind.STATUS_ACTIVE, bind.status());
        assertTrue(binds.findNameConflict(A).isEmpty());
    }
}

package online.yudream.base.plugin.registrationprovision.application;

import java.lang.reflect.Proxy;
import java.util.*;
import online.yudream.base.plugin.accountrisk.api.AccountRiskApi;
import online.yudream.base.plugin.registrationprovision.api.QqGroupMembership;
import online.yudream.base.plugin.registrationprovision.api.WebsiteAccounts;
import online.yudream.base.plugin.registrationprovision.api.WebsiteAccounts.Standing;
import online.yudream.base.plugin.registrationprovision.api.WebsitePrimaryAdmission.Decision;
import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.registrationreview.api.RegistrationReviewApi;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 「在 QQ 群内才能进服」对主号、小号同样生效；查不到时说明是暂时故障。合成数据，不连数据库。 */
class GroupEntryDecisionTest {
    static final String MAIN = "a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7", ALT = "b8b8b8b8b8b8b8b8b8b8b8b8b8b8b8b8";
    final Map<String, Map<String, Object>> docs = new HashMap<>();
    @SuppressWarnings("unchecked")
    final PluginDocumentStore store = stub(PluginDocumentStore.class, (name, a) -> switch (name) {
        case "save" -> { docs.put(a[0] + ":" + a[1], (Map<String, Object>) a[2]); yield a[2]; }
        case "findById" -> Optional.ofNullable(docs.get(a[0] + ":" + a[1]));
        default -> throw new UnsupportedOperationException(name);
    });
    final PluginSkinService skin = stub(PluginSkinService.class, (name, a) -> {
        if (!name.equals("findProfileByUuid")) throw new UnsupportedOperationException(name);
        return List.of(MAIN, ALT).contains(a[0]) ? Optional.of(new PluginSkinProfile((String) a[0], "Role", "1001", null, null, 0L)) : Optional.empty();
    });
    boolean required = true;
    String refusal = null;
    boolean groupDown = false;
    final List<WebsiteAccounts.Account> asked = new ArrayList<>();
    final QqGroupMembership membership = new QqGroupMembership() {
        @Override public Status status(String owner) { return Status.UNKNOWN; }
        @Override public boolean entryRequired() { return required; }
        @Override public Optional<String> entryRefusal(WebsiteAccounts.Account account) {
            if (groupDown) throw new IllegalStateException("mongo timeout");
            asked.add(account);
            return Optional.ofNullable(refusal);
        }
    };
    boolean approved = true;
    String risk = "ALLOW";
    boolean riskInstalled = true;
    boolean reviewDown = false;
    String userStatus = "ACTIVE";
    final RegistrationReviewApi review = owner -> Optional.of(new RegistrationReviewApi.Admission(owner, approved ? "approved" : "pending", approved, approved, "triple", 55L));
    final PluginUserService users = stub(PluginUserService.class, (name, a) ->
            Optional.of(new PluginUserProfile((Long) a[0], "fixture", null, null, null, null, null, userStatus)));
    final FrameworkServices framework = stub(FrameworkServices.class, (name, a) -> users);
    final PluginContext context = stub(PluginContext.class, (name, a) -> switch (name) {
        case "service" -> switch ((String) a[0]) {
            case "registration-review" -> reviewDown ? Optional.empty() : Optional.of(review);
            case "yudream-skin" -> Optional.of(skin);
            case "account-risk" -> Optional.of(stub(AccountRiskApi.class, (call, args) -> decisionOf(risk)));
            default -> Optional.empty();
        };
        case "services" -> List.of(membership);
        case "dependencyAvailable" -> !a[0].equals("account-risk") || riskInstalled;
        case "framework" -> framework;
        default -> throw new UnsupportedOperationException(name);
    });

    static Object decisionOf(String status) {
        try {
            var type = AccountRiskApi.Decision.class;
            var constructor = type.getDeclaredConstructors()[0];
            Object[] values = new Object[constructor.getParameterCount()];
            for (int index = 0; index < values.length; index++) {
                var component = type.getRecordComponents()[index];
                values[index] = component.getName().equals("status") ? status : component.getType() == int.class ? 0
                        : component.getType() == long.class ? 0L : component.getType() == boolean.class ? false
                        : component.getType() == double.class ? 0d : null;
            }
            constructor.setAccessible(true);
            return constructor.newInstance(values);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    ProvisionService service() {
        new ProvisionRepository(store).save("1001", new LinkedHashMap<>(Map.of("id", "1001", "userId", "1001", "status", "PROVISIONED",
                "profileUuid", MAIN, "profileName", "Main", "gameLoginReady", true, "startedAt", 7L)));
        return new ProvisionService(context, new ProvisionRepository(store), new ProvisionSettings(store), name -> false, name -> Optional.empty());
    }

    @Test
    void offMeansUnchanged() {
        required = false;
        refusal = "不在群";
        assertEquals(Decision.APPROVED, service().decision("Main", MAIN));
        assertEquals(Decision.UNKNOWN, service().decision("Alt", ALT));
        assertTrue(service().entryRefusal(MAIN).isEmpty());
        assertTrue(asked.isEmpty());
    }

    @Test
    void refusalCoversMainAndAltWithTheSameAccount() {
        refusal = "请先加入 QQ 群";
        for (String role : List.of(MAIN, ALT)) {
            assertEquals(Decision.DENIED, service().decision("Role", role));
            assertEquals(Optional.of(refusal), service().entryRefusal(role));
        }
        assertTrue(asked.stream().allMatch(account -> account.owner().equals("1001") && account.knownSince() == 7L));
        refusal = null;
        assertEquals(Decision.APPROVED, service().decision("Main", MAIN));
        assertEquals(Decision.UNKNOWN, service().decision("Alt", ALT));
    }

    @Test
    void temporaryFailureIsRefusedButNotCalledNotInGroup() {
        groupDown = true;
        assertEquals(Decision.DENIED, service().decision("Alt", ALT));
        assertEquals(Optional.of(ProvisionService.GROUP_CHECK_FAILED), service().entryRefusal(ALT));
        groupDown = false;
        reviewDown = true;
        assertEquals(Optional.of(ProvisionService.GROUP_CHECK_FAILED), service().entryRefusal(ALT));
    }

    @Test
    void playerWithoutWebsiteAccountIsAskedAsUnknown() {
        service().entryRefusal("cccccccccccccccccccccccccccccccc");
        assertEquals(Collections.singletonList(null), asked);
    }

    @Test
    void standingFollowsAccountReviewAndRisk() {
        assertEquals(Standing.APPROVED, service().account("1001").standing());
        approved = false;
        assertEquals(Standing.NOT_APPROVED, service().account("1001").standing());
        approved = true;
        new ProvisionSettings(store).update(Map.of("blockRiskReview", true));
        for (String status : List.of("BLOCKED", "REVIEW")) {
            risk = status;
            assertEquals(Standing.RESTRICTED, service().account("1001").standing());
        }
        riskInstalled = false;
        assertEquals(Standing.APPROVED, service().account("1001").standing());
        userStatus = "DISABLED";
        assertEquals(Standing.DISABLED, service().account("1001").standing());
        reviewDown = true;
        assertThrows(IllegalStateException.class, () -> service().account("1001"), "查不到不等于未通过");
    }

    interface Call { Object on(String name, Object[] args); }

    static <T> T stub(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(GroupEntryDecisionTest.class.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> call.on(method.getName(), args)));
    }
}

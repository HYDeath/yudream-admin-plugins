package online.yudream.plugin.qqrobot.bridge;

import online.yudream.base.plugin.registrationprovision.api.WebsitePrimaryAdmission;
import online.yudream.base.plugin.registrationprovision.api.WebsiteRoles;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.qqrobot.application.service.BindCodeService;
import online.yudream.plugin.qqrobot.application.service.BindingService;
import online.yudream.plugin.qqrobot.application.service.SettingsService;
import online.yudream.plugin.qqrobot.application.service.WebsiteGameBinding;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 进服被拒的说明：退群停用、解绑停用与未过审必须能区分。合成数据。 */
class AdmissionMessageTest {
    static final String ROLE = "00000000-0000-4000-8000-0000000000a1";
    static final String REVIEW = "官网主号当前未获准入，请返回官网查看审核状态。";

    final Map<String, Map<String, Object>> docs = new LinkedHashMap<>();
    @SuppressWarnings("unchecked")
    final PluginDocumentStore store = proxy(PluginDocumentStore.class, (name, a) -> switch (name) {
        case "save" -> { docs.put(a[0] + "/" + a[1], (Map<String, Object>) a[2]); yield a[2]; }
        case "findById" -> Optional.ofNullable(docs.get(a[0] + "/" + a[1]));
        case "findAll", "findByField" -> List.of();
        default -> 0L;
    });
    WebsitePrimaryAdmission.Decision decision = WebsitePrimaryAdmission.Decision.DENIED;
    WebsiteRoles.RoleLogin role;
    boolean rolesDown = false;
    boolean required = false;
    String refusal = null;
    boolean gateDown = false;
    int gateCalls = 0;
    final WebsitePrimaryAdmission admission = new WebsitePrimaryAdmission() {
        @Override public Decision decision(String player, String uuid) { return decision; }
        @Override public Optional<String> entryRefusal(String uuid) {
            gateCalls++;
            if (gateDown) throw new IllegalStateException("down");
            return Optional.ofNullable(refusal);
        }
    };
    final WebsiteRoles roles = proxy(WebsiteRoles.class, (name, a) -> {
        if (rolesDown || !"roleLogin".equals(name)) throw new IllegalStateException("游戏档案暂时无法读取");
        return Optional.ofNullable(role);
    });
    final PluginContext context = proxy(PluginContext.class, (name, a) -> switch (name) {
        case "dependencyAvailable" -> true;
        case "service" -> Optional.of(a[1] == WebsiteRoles.class ? roles : admission);
        default -> throw new UnsupportedOperationException(name);
    });

    BridgeHub.AdmissionDecision join() {
        return join("survival", ROLE);
    }

    BridgeHub.AdmissionDecision join(String server, String uuid) {
        var settings = new SettingsService(store);
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("forcedServers", List.of("survival"));
        document.put("groupEntryRequired", required);
        document.put("groupEntryUnlinked", "block");
        docs.put("qqrobot-settings/bind", document);
        var bindings = new BindingService(store, settings);
        var hub = new BridgeHub(settings, new BindCodeService(), bindings, null, null, null, null);
        hub.attachWebsiteBinding(new WebsiteGameBinding(context, null, bindings));
        return hub.proxyAdmission("Role", uuid, server);
    }

    static WebsiteRoles.RoleLogin role(boolean primary, boolean locked, String reason) {
        return new WebsiteRoles.RoleLogin("42", ROLE, "Role", primary, locked, reason);
    }

    @Test
    void groupLeaveNamesMainOrAltAndHowToReturn() {
        role = role(true, true, "qq-group-leave");
        assertEquals("你已退出 QQ 群，主号「Role」的游戏登录已停用，游戏 ID 仍为你保留。\n请先重新加入 QQ 群，再到官网重新开通。", join().message());
        role = role(false, true, "qq-group-leave");
        assertEquals("你已退出 QQ 群，小号「Role」的游戏登录已停用，游戏 ID 仍为你保留。\n请先重新加入 QQ 群，再到官网重新开通。", join().message());
        assertFalse(join().allowed());
    }

    @Test
    void unboundAltIsNotDescribedAsGroupLeave() {
        role = role(false, true, "alt-unbind");
        String message = join().message();
        assertTrue(message.startsWith("小号「Role」已解绑"), message);
        assertFalse(message.contains("退出 QQ 群") || message.contains("审核"), message);
    }

    @Test
    void unlockedDeniedRoleStillGetsReviewMessage() {
        role = role(true, false, "");
        assertEquals(REVIEW, join().message());
    }

    @Test
    void lookupFailureStaysDeniedWithReviewMessage() {
        rolesDown = true;
        assertFalse(join().allowed());
        assertEquals(REVIEW, join().message());
    }

    @Test
    void approvedRoleIsAllowedWithoutMessage() {
        decision = WebsitePrimaryAdmission.Decision.APPROVED;
        assertTrue(join().allowed());
        assertEquals("", join().message());
    }

    @Test
    void groupRequirementAppliesToEveryServerAndToAlts() {
        required = true;
        refusal = "进服需要先加入 QQ 群。";
        decision = WebsitePrimaryAdmission.Decision.UNKNOWN; // 小号
        for (String server : List.of("survival", "minigame")) {
            assertFalse(join(server, ROLE).allowed(), server);
            assertEquals(refusal, join(server, ROLE).message());
        }
        decision = WebsitePrimaryAdmission.Decision.DENIED; // 主号
        assertEquals(refusal, join().message());
        role = role(true, true, "qq-group-leave");
        assertTrue(join().message().startsWith("你已退出 QQ 群"), "已停用的先说明怎么重新开通");
    }

    @Test
    void groupLookupFailureIsDescribedAsTemporary() {
        required = true;
        gateDown = true;
        decision = WebsitePrimaryAdmission.Decision.UNKNOWN;
        assertFalse(join("minigame", ROLE).allowed());
        assertTrue(join("minigame", ROLE).message().contains("稍后重试"));
        assertFalse(join("minigame", ROLE).message().contains("不在"));
        assertFalse(join("minigame", "").allowed(), "无法确认身份时不放行");
    }

    @Test
    void requirementOffAsksNothing() {
        refusal = "x";
        decision = WebsitePrimaryAdmission.Decision.APPROVED;
        assertTrue(join().allowed());
        assertTrue(join("minigame", ROLE).allowed());
        assertTrue(join("minigame", "").allowed());
        assertEquals(0, gateCalls);
    }

    interface Call { Object on(String name, Object[] args); }

    static <T> T proxy(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(AdmissionMessageTest.class.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> call.on(method.getName(), args)));
    }
}

package online.yudream.base.plugin.registrationprovision.interfaces;

import java.lang.reflect.Proxy;
import java.util.*;
import online.yudream.base.plugin.registrationprovision.application.ProvisionService;
import online.yudream.base.plugin.registrationprovision.application.ProvisionSettings;
import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * QQ 注册把官网用户名设为游戏 ID：本人查询自己的 ID 不能报「已被绑定」。
 * 合成数据，不连接真实用户库、皮肤库或 YGLogin。
 */
class ProvisionNameCheckEndpointTest {
    static final long OWNER = 7001L;
    static final long OTHER = 7002L;

    final Map<String, Long> siteUsers = new HashMap<>(Map.of("player1216", OWNER, "taken1216", OTHER));
    final Map<String, String> gameHolders = new HashMap<>();

    final PluginUserService users = (PluginUserService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginUserService.class}, (p, m, a) -> switch (m.getName()) {
                case "findByUsername" -> Optional.ofNullable(siteUsers.get((String) a[0]))
                        .map(id -> new PluginUserProfile(id, (String) a[0], null, null, null, null, null, "ACTIVE"));
                default -> throw new UnsupportedOperationException(m.getName());
            });
    final FrameworkServices framework = (FrameworkServices) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{FrameworkServices.class}, (p, m, a) -> {
                if (!m.getName().equals("users")) throw new UnsupportedOperationException(m.getName());
                return users;
            });
    final PluginContext context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginContext.class}, (p, m, a) -> switch (m.getName()) {
                case "service" -> Optional.empty();
                case "framework" -> framework;
                default -> throw new UnsupportedOperationException(m.getName());
            });
    final PluginDocumentStore store = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginDocumentStore.class}, (p, m, a) -> switch (m.getName()) {
                case "findById" -> Optional.empty();
                default -> throw new UnsupportedOperationException(m.getName());
            });

    ProvisionController controller() {
        ProvisionService service = new ProvisionService(context, new ProvisionRepository(store), new ProvisionSettings(store),
                name -> false, name -> Optional.empty())
                .withNameHolder(name -> Optional.ofNullable(gameHolders.get(name.toLowerCase(Locale.ROOT))));
        return new ProvisionController(service, new ProvisionSettings(store));
    }

    static PluginHttpRequest get(String path, String name, Long userId) {
        return new PluginHttpRequest("GET", path, Map.of(), Map.of("name", List.of(name)), null,
                userId == null ? null : new PluginPrincipal(userId, List.of()));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> body(PluginHttpResponse response) {
        assertEquals(200, response.status(), String.valueOf(response.body()));
        return (Map<String, Object>) response.body();
    }

    @Test void ownSiteUsernameIsAvailableToItsOwner() {
        var out = body(controller().myNameCheck(get("/me/name-check", "player1216", OWNER)));
        assertEquals(true, out.get("available"), out.toString());
        assertEquals(true, out.get("premiumChecked"));
    }

    @Test void ownSiteUsernameMatchesCaseInsensitively() {
        var out = body(controller().myNameCheck(get("/me/name-check", "Player1216", OWNER)));
        assertEquals(true, out.get("available"), out.toString());
    }

    @Test void someoneElsesSiteUsernameIsStillTaken() {
        var out = body(controller().myNameCheck(get("/me/name-check", "taken1216", OWNER)));
        assertEquals(false, out.get("available"));
        assertEquals("taken", out.get("reason"));
    }

    @Test void anotherPlayersGameProfileIsStillTaken() {
        gameHolders.put("player1216", "OtherHolder");
        var out = body(controller().myNameCheck(get("/me/name-check", "player1216", OWNER)));
        assertEquals(false, out.get("available"));
        assertEquals("taken", out.get("reason"));
    }

    @Test void meEndpointWithoutSessionIs401NotTaken() {
        PluginHttpResponse response = controller().myNameCheck(get("/me/name-check", "player1216", null));
        assertEquals(401, response.status());
        assertFalse(response.wrapped());
        assertEquals(401, ((Map<?, ?>) response.body()).get("code"));
    }

    @Test void principalWithoutUserIdIs401() {
        PluginHttpRequest request = new PluginHttpRequest("GET", "/me/name-check", Map.of(), Map.of("name", List.of("player1216")),
                null, new PluginPrincipal(null, List.of()));
        assertEquals(401, controller().myNameCheck(request).status());
    }

    @Test void meAndPublicGiveTheSameResponseForTheSameRequester() {
        var me = body(controller().myNameCheck(get("/me/name-check", "player1216", OWNER)));
        var pub = body(controller().nameCheck(get("/public/name-check", "player1216", OWNER)));
        assertEquals(pub, me);
    }

    @Test void publicEndpointStaysAnonymousFriendly() {
        var out = body(controller().nameCheck(get("/public/name-check", "player1216", null)));
        assertEquals(false, out.get("available"), "anonymous visitor sees the site username as taken");
        var free = body(controller().nameCheck(get("/public/name-check", "fresh1216", null)));
        assertEquals(true, free.get("available"));
    }

    @Test void invalidNameIsRejectedOnBothEndpoints() {
        assertEquals("invalid", body(controller().myNameCheck(get("/me/name-check", "a!", OWNER))).get("reason"));
        assertEquals("invalid", body(controller().nameCheck(get("/public/name-check", "a!", null))).get("reason"));
    }
}

package online.yudream.base.plugin.mcguild.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import online.yudream.base.plugin.mcguild.bootstrap.McGuildPlugin;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildBinding;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildMember;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;
import online.yudream.base.plugin.mcguild.domain.valobj.SyncState;
import online.yudream.base.plugin.mcguild.infrastructure.repository.GuildDocumentRepository;
import online.yudream.base.plugin.mcguild.interfaces.controller.GuildAdminController;
import online.yudream.base.plugin.mcguild.interfaces.controller.GuildPublicController;
import online.yudream.base.plugin.mcguild.interfaces.controller.GuildUserController;
import online.yudream.base.plugin.mcguild.support.FakeDocumentStore;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import org.junit.jupiter.api.Assertions;

/**
 * 端点权限契约：
 * <ul>
 *   <li>/public/** 的 permission 必须为空（官网匿名可访问）；</li>
 *   <li>/me/**、/admin/** 必须有权限（否则自助与管理面就裸奔）；</li>
 *   <li>插件身份、code 与权限码保持一致。</li>
 * </ul>
 */
class EndpointPermissionTest {

    private static List<Method> endpoints(Class<?> controller) {
        return java.util.Arrays.stream(controller.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(PluginHttpEndpoint.class))
                .toList();
    }

    @Test
    void publicEndpointsDeclareNoPermission() {
        List<Method> methods = endpoints(GuildPublicController.class);
        assertFalse(methods.isEmpty(), "公开面至少要有端点");
        for (Method method : methods) {
            PluginHttpEndpoint endpoint = method.getAnnotation(PluginHttpEndpoint.class);
            assertTrue(endpoint.path().startsWith("/public/"), method.getName() + " 公开端点路径必须以 /public/ 开头");
            assertEquals("", endpoint.permission(), method.getName() + " 公开端点不能声明权限");
        }
    }

    @Test
    void userEndpointsRequireLoginAndViewPermission() {
        List<Method> methods = endpoints(GuildUserController.class);
        assertFalse(methods.isEmpty());
        for (Method method : methods) {
            PluginHttpEndpoint endpoint = method.getAnnotation(PluginHttpEndpoint.class);
            assertTrue(endpoint.path().startsWith("/me/"), method.getName() + " 自助端点必须以 /me/ 开头");
            assertEquals(McGuildPlugin.VIEW_PERMISSION, endpoint.permission(),
                    method.getName() + " 自助端点必须要求登录视图权限");
        }
    }

    @Test
    void adminEndpointsRequireManagePermission() {
        List<Method> methods = endpoints(GuildAdminController.class);
        assertFalse(methods.isEmpty());
        for (Method method : methods) {
            PluginHttpEndpoint endpoint = method.getAnnotation(PluginHttpEndpoint.class);
            assertTrue(endpoint.path().startsWith("/admin/"), method.getName() + " 管理端点必须以 /admin/ 开头");
            assertEquals(McGuildPlugin.MANAGE_PERMISSION, endpoint.permission(),
                    method.getName() + " 管理端点必须要求管理权限");
        }
    }

    @Test
    void pluginMetadataMatchesCode() {
        assertTrue(YuDreamPlugin.class.isAssignableFrom(McGuildPlugin.class));
        Assertions.assertEquals("mc-guild", McGuildPlugin.CODE);
        Assertions.assertEquals("plugin:mc-guild:view", McGuildPlugin.VIEW_PERMISSION);
        Assertions.assertEquals("plugin:mc-guild:manage", McGuildPlugin.MANAGE_PERMISSION);
    }

    /* ---------- 查询与绑定：公开面不泄漏绑定信息 ---------- */

    private static GuildDocumentRepository repo(FakeDocumentStore store) {
        return new GuildDocumentRepository(store);
    }

    @Test
    void publicMetaCarriesTermsAndDefaults() {
        FakeDocumentStore store = new FakeDocumentStore();
        GuildDocumentRepository repository = repo(store);
        repository.saveSettings(GuildSettings.defaults());
        var settings = new online.yudream.base.plugin.mcguild.application.service.GuildSettingsService(repository);
        var bindings = new online.yudream.base.plugin.mcguild.application.service.GuildBindingService(repository, settings);
        var query = new online.yudream.base.plugin.mcguild.application.service.GuildQueryService(repository, settings, bindings);
        var meta = query.meta();
        assertEquals(true, meta.publicEnabled());
        assertEquals("level", meta.defaultSort());
        assertEquals("会长", meta.terms().get("LEADER"));
    }

    @Test
    void detailWithoutBindingShowsNoneRole() {
        FakeDocumentStore store = new FakeDocumentStore();
        GuildDocumentRepository repository = repo(store);
        String uuid = "11111111-2222-3333-4444-555555555555";
        repository.saveGuild(new Guild("g1", "黎明", "DM", uuid, "Alice", 3, 100, 50, "口号", "",
                1L, List.of(new GuildMember(uuid, "Alice", "owner", 10, 1))));
        var settings = new online.yudream.base.plugin.mcguild.application.service.GuildSettingsService(repository);
        var bindings = new online.yudream.base.plugin.mcguild.application.service.GuildBindingService(repository, settings);
        var query = new online.yudream.base.plugin.mcguild.application.service.GuildQueryService(repository, settings, bindings);
        var detail = query.detail("g1", "");
        assertEquals("NONE", detail.viewerRole());
        assertFalse(detail.canEditLogo());
        assertNull(query.detail("missing", ""));
    }

    @Test
    void syncStateRoundTrip() {
        FakeDocumentStore store = new FakeDocumentStore();
        GuildDocumentRepository repository = repo(store);
        repository.saveSyncState(new SyncState(123L, 7, 70, "manual", false, "同步失败：数据源不可达"));
        SyncState state = repository.findSyncState().orElseThrow();
        assertEquals(123L, state.lastSyncedAt());
        assertEquals(7, state.guildCount());
        assertFalse(state.ok());
    }

    @Test
    void bindingIsStoredByUserIdOnly() {
        FakeDocumentStore store = new FakeDocumentStore();
        GuildDocumentRepository repository = repo(store);
        repository.saveBinding(GuildBinding.pending("42", "11111111-2222-3333-4444-555555555555", "Alice", "g1", 1L));
        assertTrue(repository.findBinding("42").isPresent());
        assertTrue(repository.findBinding("43").isEmpty());
        // UUID 归一化：写入带横线，读回是归一化形式
        assertEquals("11111111222233334444555555555555", repository.findBinding("42").orElseThrow().playerUuid());
        assertTrue(repository.findBinding("42").orElseThrow().status().equals(GuildBinding.PENDING));
        Map<String, Object> raw = store.findById("bindings", "42").orElseThrow();
        assertEquals("42", raw.get("userId"));
    }
}

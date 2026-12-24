package online.yudream.base.plugin.accountidentity.interfaces;

import online.yudream.base.plugin.accountidentity.application.IdentityService;
import online.yudream.base.plugin.accountidentity.application.IdentitySettings;
import online.yudream.base.plugin.accountidentity.infrastructure.IdentityRepository;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 改名回推 /bridge/official/rename-sync：透传正版档案服务的核对结果。 */
class IdentityControllerTest {

    private static final String TOKEN = "t".repeat(40);
    private static final String UUID = "0123456789abcdef0123456789abcdef";

    /** 只用到 documents() 和 secrets()，其余接口方法不应被调用。 */
    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Map<String, Object> answers) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (!answers.containsKey(method.getName())) {
                throw new UnsupportedOperationException(method.getName());
            }
            return answers.get(method.getName());
        });
    }

    private static IdentityController controller(List<String> asked, Map<String, Object> result) {
        PluginDocumentStore documents = proxy(PluginDocumentStore.class, Map.of());
        PluginSecretStore secrets = proxy(PluginSecretStore.class,
                Map.of("get", Optional.of(TOKEN.getBytes(StandardCharsets.UTF_8))));
        IdentitySettings settings = new IdentitySettings(
                proxy(PluginContext.class, Map.of("documents", documents, "secrets", secrets)));
        return new IdentityController(new IdentityService(new IdentityRepository(documents)), settings, uuid -> {
            asked.add(uuid);
            return result;
        });
    }

    private static PluginHttpRequest renameSync(String token) {
        return new PluginHttpRequest("POST", "/bridge/official/rename-sync",
                Map.of("X-Identity-Bridge-Token", List.of(token)), Map.of(),
                "{\"premiumId\":\"01234567-89AB-CDEF-0123-456789ABCDEF\",\"oldName\":\"OldName\",\"newName\":\"Forged\"}",
                null);
    }

    @Test
    void renameSyncReturnsLinkedResult() {
        List<String> asked = new ArrayList<>();
        Map<String, Object> linked = new LinkedHashMap<>();
        linked.put("officialUuid", UUID);
        linked.put("name", "OldName");
        linked.put("officialName", "NewName");
        linked.put("renamed", false);
        linked.put("conflict", "新名称已被占用");

        PluginHttpResponse response = controller(asked, linked).officialRenameSync(renameSync(TOKEN));

        assertEquals(200, response.status());
        // 请求里的新名称不被采信，返回值来自核对结果
        assertEquals(linked, response.body());
        assertEquals("no-store", response.headers().get("Cache-Control"));
        assertEquals(List.of(UUID), asked);
    }

    @Test
    void renameSyncRejectsWrongToken() {
        List<String> asked = new ArrayList<>();

        PluginHttpResponse response = controller(asked, Map.of()).officialRenameSync(renameSync("x".repeat(40)));

        assertEquals(401, response.status());
        assertTrue(asked.isEmpty());
    }
}

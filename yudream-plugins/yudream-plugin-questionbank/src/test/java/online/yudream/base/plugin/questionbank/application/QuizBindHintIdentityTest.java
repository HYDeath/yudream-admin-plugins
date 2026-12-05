package online.yudream.base.plugin.questionbank.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import online.yudream.base.plugin.questionbank.infrastructure.FakeDocumentStore;
import online.yudream.base.plugin.questionbank.infrastructure.QuizScoreRepository;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import org.junit.jupiter.api.Test;

/**
 * 1.4.17 绑定提示：答对后的绑定检查按消息身份查。官方机器人用 member_openid 查，
 * 不回退到同名 QQ 号；milky 查不到身份时仍按 QQ 号兼容旧绑定。
 */
class QuizBindHintIdentityTest {
    private final List<PluginMessagingIdentity> identityLookups = new ArrayList<>();
    private final List<String> qqLookups = new ArrayList<>();

    private QuizScoreService service(String boundOpenid, String boundQq) {
        PluginUserProfile user = new PluginUserProfile(7L, "u7", "用户7", null, null, null, null, "ACTIVE");
        PluginUserService users = (PluginUserService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PluginUserService.class}, (p, m, a) -> switch (m.getName()) {
                    case "findByMessagingIdentity" -> {
                        PluginMessagingIdentity id = (PluginMessagingIdentity) a[0];
                        identityLookups.add(id);
                        yield id.identity().equals(boundOpenid) ? Optional.of(user) : Optional.empty();
                    }
                    case "findByQq" -> {
                        qqLookups.add((String) a[0]);
                        yield a[0].equals(boundQq) ? Optional.of(user) : Optional.empty();
                    }
                    default -> throw new UnsupportedOperationException(m.getName());
                });
        FrameworkServices framework = (FrameworkServices) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{FrameworkServices.class}, (p, m, a) -> {
                    if (m.getName().equals("users")) return users;
                    throw new UnsupportedOperationException(m.getName());
                });
        return new QuizScoreService(new QuizScoreRepository(new FakeDocumentStore()), framework);
    }

    private static PluginMessagingIdentity official(String openid) {
        return new PluginMessagingIdentity("official", "member_openid", openid, "app-1", "GROUP_OPENID", "conn-official");
    }

    @Test
    void officialMemberBoundByOpenidIsBound() {
        assertTrue(service("OPENID_A", null).isBound("OPENID_A", official("OPENID_A")));
        assertEquals("member_openid", identityLookups.getFirst().identityType());
        assertEquals("GROUP_OPENID", identityLookups.getFirst().groupOpenid());
    }

    @Test
    void officialMemberNeverFallsBackToQqNumber() {
        // 同一字符串恰好是某个 QQ 号的绑定：官方身份不能借用
        assertFalse(service(null, "OPENID_B").isBound("OPENID_B", official("OPENID_B")));
        assertTrue(qqLookups.isEmpty());
    }

    @Test
    void milkyFallsBackToLegacyQqBinding() {
        var milky = new PluginMessagingIdentity("milky", "qq", "10001", null, null, "conn-milky");
        assertTrue(service(null, "10001").isBound("10001", milky));
        assertEquals(List.of("10001"), qqLookups);
    }

    @Test
    void blankIdentityIsNeverBound() {
        assertFalse(service("x", "x").isBound("", official("")));
    }
}

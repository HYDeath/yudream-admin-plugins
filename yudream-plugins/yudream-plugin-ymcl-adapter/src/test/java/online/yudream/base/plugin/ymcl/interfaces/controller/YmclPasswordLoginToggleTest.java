package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.ymcl.api.YmclContributionProvider;
import online.yudream.base.plugin.ymcl.application.service.YmclContributionAggregator;
import online.yudream.base.plugin.ymcl.application.service.YmclEventBus;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 域身份里的「启动器账号密码登录」开关：关闭后 capabilities 不再宣告 password 方法。 */
class YmclPasswordLoginToggleTest {
    private final YmclPdsTestSupport.Documents documents = new YmclPdsTestSupport.Documents();
    private final YmclChromeHomeController chrome = new YmclChromeHomeController(documents, new YmclEventBus(),
            new YmclContributionAggregator(null) {
                @Override
                public List<YmclContributionProvider> providers() {
                    return List.of();
                }
            });
    private final YmclCapabilitiesController capabilities = new YmclCapabilitiesController("ymcl-adapter", "test",
            documents, () -> "站点", () -> "https://yg.example", () -> false, () -> false, () -> false);

    private void putDomain(String json) {
        PluginHttpRequest request = new PluginHttpRequest("PUT", "/v1/chrome/domain", Map.of(), Map.of(), json,
                Map.of(), null);
        assertEquals(200, chrome.putDomain(request).status());
    }

    @SuppressWarnings("unchecked")
    private List<String> methodTypes() {
        Map<String, Object> auth = (Map<String, Object>) capabilities.buildCapabilities("https://yg.example").get("auth");
        return ((List<Map<String, Object>>) auth.get("methods")).stream()
                .map(method -> String.valueOf(method.get("type")))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private Object storedFlag() {
        PluginHttpRequest request = new PluginHttpRequest("GET", "/v1/chrome/domain", Map.of(), Map.of(), null,
                Map.of(), null);
        return ((Map<String, Object>) chrome.getDomain(request).body()).get("password_login");
    }

    @Test
    void qqOnlySurvivesLegacySavesAndDisablesRegistration() {
        putDomain("{\"name\":\"瑶光天工\",\"qq_only\":true}");
        putDomain("{\"name\":\"新版名称\"}");
        assertEquals(List.of("external"), methodTypes());
        var auth = (Map<?, ?>) capabilities.buildCapabilities("https://yg.example").get("auth");
        assertEquals(Map.of("enabled", false), auth.get("registration"));
        putDomain("{\"name\":\"瑶光天工\",\"qq_only\":false}");
        assertEquals(List.of("password", "oauth-web", "external"), methodTypes());
    }

    @Test
    void passwordLoginIsAdvertisedByDefault() {
        assertEquals(List.of("password", "oauth-web", "external"), methodTypes());
        assertEquals(true, storedFlag());
    }

    @Test
    void disablingPasswordLoginRemovesOnlyThePasswordMethod() {
        putDomain("{\"name\":\"瑶光天工\",\"password_login\":false}");
        assertEquals(List.of("oauth-web", "external"), methodTypes());
        assertEquals(false, storedFlag());
    }

    @Test
    void savingWithoutTheFieldKeepsPasswordLoginOn() {
        putDomain("{\"name\":\"瑶光天工\",\"password_login\":false}");
        putDomain("{\"name\":\"瑶光天工\"}");
        assertEquals(List.of("password", "oauth-web", "external"), methodTypes());
    }
}

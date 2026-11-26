package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginSseStream;
import online.yudream.base.plugin.ymcl.api.YmclContributionProvider;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.application.service.YmclContributionAggregator;
import online.yudream.base.plugin.ymcl.application.service.YmclEventBus;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class YmclHomeConfigTest {
    private final YmclPdsTestSupport.Documents documents = new YmclPdsTestSupport.Documents();
    private final YmclEventBus events = new YmclEventBus();
    private final YmclContributionAggregator aggregator = new YmclContributionAggregator(null) {
        @Override
        public List<YmclContributionProvider> providers() {
            return List.of();
        }
    };
    private final YmclChromeHomeController controller = new YmclChromeHomeController(documents, events, aggregator);

    @Test
    void capabilityVersionMatchesPackagedDescriptor() throws Exception {
        try (var descriptor = YmclAdapterPlugin.class.getResourceAsStream("/plugin.yml")) {
            assertNotNull(descriptor);
            String version = new String(descriptor.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(line -> line.startsWith("version:"))
                    .map(line -> line.substring("version:".length()).trim())
                    .findFirst().orElseThrow();
            assertEquals(version, YmclAdapterPlugin.VERSION);
        }
    }

    @Test
    void pluginManagementAliasesUseTheDesignPermission() throws Exception {
        for (String method : List.of("adminGet", "adminPut")) {
            var endpoint = YmclChromeHomeController.class.getMethod(method, PluginHttpRequest.class)
                    .getAnnotation(PluginHttpEndpoint.class);
            assertEquals("/v1/admin/home", endpoint.path());
            assertEquals(YmclAdapterPlugin.DESIGN_PERMISSION, endpoint.permission());
        }
    }

    @Test
    void publishedLandingAndExtensionsSurviveStorageAndManifest() {
        String body = """
                {
                  "schemaVersion": 1, "locked": false, "cards": [],
                  "extension": {"retained": true},
                  "landing": {
                    "enabled": true, "title": "域首页", "description": "欢迎回家",
                    "slides": [
                      {"id": "one", "image": "https://example.com/one.jpg"},
                      {"id": "two", "video": "/two.mp4", "title": "活动视频"},
                      {"id": "three", "image": "/three.jpg", "title": "活动"}
                    ],
                    "interval": 7, "overlay": 35, "focusSources": ["forum:posts"],
                    "featuredServerId": "9007199254740993",
                    "music": {"url": "/music.mp3", "title": "主题曲", "autoplay": true, "volume": 25},
                    "futureExtension": {"retained": true}
                  }
                }
                """;
        List<String> eventTypes = new ArrayList<>();
        events.open(null).subscribe(new PluginSseStream.Subscriber() {
            public void send(String type, Object data) { eventTypes.add(type); }
            public void complete() { }
            public void error(Throwable error) { throw new AssertionError(error); }
        });
        eventTypes.clear();

        assertEquals(200, controller.adminPut(request("PUT", body)).status());
        Map<?, ?> home = (Map<?, ?>) controller.get(request("GET", null)).body();
        assertEquals(home, controller.adminGet(request("GET", null)).body());
        Map<?, ?> landing = (Map<?, ?>) home.get("landing");
		var slides = (List<?>) landing.get("slides");
		assertEquals(3, slides.size());
		assertEquals("/two.mp4", ((Map<?, ?>) slides.get(1)).get("video"));
		assertEquals("活动视频", ((Map<?, ?>) slides.get(1)).get("title"));
        assertEquals("9007199254740993", landing.get("featuredServerId"));
        assertEquals(Map.of("retained", true), landing.get("futureExtension"));
        assertEquals(Map.of("retained", true), home.get("extension"));
        assertNotNull(home.get("updatedAt"));
        assertEquals(List.of(YmclEventBus.TYPE_MANIFEST_UPDATED), eventTypes);

        var response = new YmclManifestController(aggregator, documents).manifest(request("GET", null));
        assertEquals(200, response.status());
        assertEquals(home, ((Map<?, ?>) response.body()).get("home"));
        assertFalse(response.wrapped());
    }

    @Test
    void clearingHostingRemovesLandingFromTheNextManifest() {
        Map<String, Object> stored = new LinkedHashMap<>();
        stored.put("landing", Map.of("enabled", true, "slides", List.of(Map.of("id", "one", "image", "/one.jpg"))));
        documents.save("ymcl_chrome_home", "home", stored);

        assertEquals(200, controller.put(request("PUT", "{\"schemaVersion\":1,\"locked\":false,\"cards\":[]}")).status());
        Map<?, ?> manifest = (Map<?, ?>) new YmclManifestController(aggregator, documents)
                .manifest(request("GET", null)).body();
        Map<?, ?> home = (Map<?, ?>) manifest.get("home");
        assertFalse(home.containsKey("landing"));
        assertEquals(List.of(), home.get("cards"));
    }

    private static PluginHttpRequest request(String method, String body) {
        return new PluginHttpRequest(method, "/v1/chrome/home", Map.of(), Map.of(), body, Map.of(), null);
    }
}

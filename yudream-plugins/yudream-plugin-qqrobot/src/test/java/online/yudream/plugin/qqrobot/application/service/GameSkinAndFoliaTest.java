package online.yudream.plugin.qqrobot.application.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GameSkinAndFoliaTest {
    private static String skin(int color) throws Exception {
        var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(40, 8, color); // transparent hat except its top-left face pixel
        image.setRGB(9, 9, 0xff336633);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    @Test
    void sameNameOnTwoServersKeepsDistinctHatLayers() throws Exception {
        var avatars = new AvatarService(true);
        avatars.remember("alpha", "Alex", skin(0xffff0000), true);
        avatars.remember("beta", "alex", skin(0xff0000ff), false);
        assertTrue(avatars.head("Alex").isEmpty());
        var uri = avatars.head("alpha", "ALEX");
        var head = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(uri.substring(uri.indexOf(',') + 1))));
        assertEquals(0xffff0000, head.getRGB(0, 0));
        assertEquals(0xff336633, head.getRGB(3, 3));
        assertNotEquals(uri, avatars.head("beta", "Alex"));
        assertFalse(avatars.body("alpha", "Alex").isEmpty());
    }

    @Test
    void connectedServersWithoutSamplesDoNotInflateMetricCountOrHideRealZeros() {
        var scope = EasyBotImageTemplates.performance(List.of(Map.of("serverName", "等待中的服"),
                Map.of("serverName", "已采样的服", "processCpu", 0, "online", 0, "mspt", "--")));
        var rows = (List<?>) scope.get("servers");
        var first = (Map<?, ?>) rows.getFirst();
        var last = (Map<?, ?>) rows.getLast();
        assertEquals(2, scope.get("serverCount"));
        assertEquals(2, scope.get("metricCount"));
        assertEquals("已采样的服", first.get("name"));
        assertEquals(0, first.get("online"));
        assertEquals(List.of(), last.get("metrics"));
    }

    @Test
    void foliaRendersOnlyBridgeMetricsIncludingARealZero() {
        var scope = EasyBotImageTemplates.performance(List.of(Map.of("folia", true, "online", 0,
                "systemCpu", 41.5, "processCpu", 12.5, "heapUsedMiB", 932, "heapMaxMiB", 4096, "processRssMiB", 1300, "tps", 20)));
        var template = EasyBotImageTemplates.all().stream().filter(t -> t.id().equals("easybot-performance")).findFirst().orElseThrow();
        var html = TemplateService.apply(template.html(), scope);
        assertEquals(6, scope.get("metricCount"));
        for (var text : List.of("Folia", "41.5", "12.5", "932", "4096", "1300", "在线人数")) assertTrue(html.contains(text), text);
        assertEquals("离线", EasyBotImageTemplates.performance(List.of()).get("status"));
        assertFalse(html.contains(">TPS<"));
        assertFalse(html.contains(">平均刻耗时<"));
        for (var t : EasyBotImageTemplates.all()) assertEquals("https://t.alcy.cc/moez", TemplateService.randomBackgroundUrl(t.settings()));
    }
}

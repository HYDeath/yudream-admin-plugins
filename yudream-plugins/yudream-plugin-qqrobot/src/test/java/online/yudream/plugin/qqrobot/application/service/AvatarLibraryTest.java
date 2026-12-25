package online.yudream.plugin.qqrobot.application.service;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 游戏服没有上报皮肤时，头像从官网皮肤库取。 */
class AvatarLibraryTest {

    private static AvatarService.Skin skin() {
        try {
            var bytes = new ByteArrayOutputStream();
            var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
            for (int x = 0; x < 64; x++) for (int y = 0; y < 64; y++) image.setRGB(x, y, 0xFF336699);
            ImageIO.write(image, "png", bytes);
            return new AvatarService.Skin(bytes.toByteArray(), true);
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    @Test
    void readsLibraryOnceAndKeepsIt() {
        var avatars = new AvatarService(true);
        var reads = new AtomicInteger();
        avatars.attachLibrary(name -> { reads.incrementAndGet(); return "Steve".equalsIgnoreCase(name) ? Optional.of(skin()) : Optional.empty(); });
        avatars.prefetch(List.of("Steve", "Nobody", "带 空格", ""));
        assertTrue(avatars.head("survival", "Steve").startsWith("data:image/png;base64,"));
        assertTrue(avatars.body("survival", "steve").startsWith("data:image/png;base64,"));
        assertEquals("", avatars.head("survival", "Nobody"));
        assertEquals("", avatars.head("survival", "带 空格"));
        assertEquals(2, reads.get());
    }

    @Test
    void slowLibraryDoesNotAddUpAndFillsNextPicture() throws Exception {
        var avatars = new AvatarService(true);
        var open = new CountDownLatch(1);
        avatars.attachLibrary(name -> {
            try { open.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return Optional.of(skin());
        });
        List<String> names = java.util.stream.IntStream.range(0, 20).mapToObj(index -> "Player" + index).toList();
        long started = System.nanoTime();
        avatars.prefetch(names);
        names.forEach(name -> assertEquals("", avatars.head("survival", name)));
        long waited = (System.nanoTime() - started) / 1_000_000;
        assertTrue(waited < AvatarService.WAIT_MS + 1_500, "20 个人一共等了 " + waited + " 毫秒");
        open.countDown();
        Thread.sleep(400);
        names.forEach(name -> assertTrue(avatars.head("survival", name).startsWith("data:image/png")));
    }

    @Test
    void brokenLibraryLeavesAvatarEmpty() {
        var avatars = new AvatarService(true);
        avatars.attachLibrary(name -> { throw new IllegalStateException("皮肤库不可用"); });
        assertEquals("", avatars.head("survival", "Steve"));
    }
}

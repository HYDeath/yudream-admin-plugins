package online.yudream.base.plugin.skin.infrastructure.mineskin;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MineSkinClientParseTest {

    private static byte[] json(String raw) {
        return raw.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void queuedJobIsPendingAndKeepsNextRequest() {
        var outcome = MineSkinClient.parse(202, json("{\"success\":true,\"job\":{\"id\":\"abc123\",\"status\":\"waiting\"},"
                + "\"rateLimit\":{\"next\":{\"absolute\":5000,\"relative\":5}}}"), 0, 1000);
        assertEquals(MineSkinClient.State.PENDING, outcome.state());
        assertEquals("abc123", outcome.jobId());
        assertEquals(5000, outcome.nextRequestAt());
    }

    @Test
    void completedJobCarriesSignedTexture() {
        var outcome = MineSkinClient.parse(200, json("{\"job\":{\"id\":\"j\",\"status\":\"completed\"},\"skin\":{\"uuid\":\"u1\","
                + "\"texture\":{\"data\":{\"value\":\"VAL\",\"signature\":\"SIG\"},\"url\":{\"skin\":\"https://textures.minecraft.net/texture/x\"}}}}"),
                0, 1000);
        assertEquals(MineSkinClient.State.COMPLETED, outcome.state());
        assertEquals("VAL", outcome.value());
        assertEquals("SIG", outcome.signature());
        assertEquals("u1", outcome.mineskinUuid());
    }

    @Test
    void rateLimitedWaitsAtLeastSixSeconds() {
        var outcome = MineSkinClient.parse(429, json("{\"success\":false,\"errors\":[{\"code\":\"rate_limit\"}]}"), 0, 1000);
        assertEquals(MineSkinClient.State.RATE_LIMITED, outcome.state());
        assertTrue(outcome.nextRequestAt() >= 7000);
    }

    @Test
    void failedJobAndGarbageAreFailures() {
        assertEquals(MineSkinClient.State.FAILED, MineSkinClient.parse(200,
                json("{\"job\":{\"id\":\"j\",\"status\":\"failed\"}}"), 0, 1000).state());
        assertEquals(MineSkinClient.State.FAILED, MineSkinClient.parse(502, json("<html>"), 0, 1000).state());
    }
}

package online.yudream.base.plugin.registrationprovision.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 官方接口的应答处理，替换 send()，不联网。 */
class OfficialNamesTest {
    static final String ID = "069a79f444e94726a5befca90e38aaf5", OTHER = "853c80ef3c3749fdaa49938b674adae6";
    static final String LOOKUP = "https://api.minecraftservices.com/minecraft/profile/lookup/";
    static final String SESSION = "https://sessionserver.mojang.com/session/minecraft/profile/";

    /** 按顺序吐出预设应答（Reply 或 IOException），记录请求。 */
    static final class Fake extends OfficialNames {
        final Deque<Object> replies = new ArrayDeque<>();
        final List<String> urls = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();

        Fake reply(int status, String body) { replies.add(new Reply(status, body)); return this; }
        Fake broken() { replies.add(new IOException("测试：断网")); return this; }

        @Override
        protected Reply send(String url, String body) throws IOException {
            urls.add(url);
            bodies.add(body);
            Object next = replies.remove();
            if (next instanceof IOException error) throw error;
            return (Reply) next;
        }
    }

    static String profile(String id, String name) { return "{\"id\":\"" + id + "\",\"name\":\"" + name + "\"}"; }

    @Test
    void okUsesOnlyFirstEndpoint() {
        var fake = new Fake().reply(200, profile(ID, "Notch"));
        assertEquals(Optional.of("Notch"), fake.nameOf(ID));
        assertEquals(List.of(LOOKUP + ID), fake.urls);
        assertNull(fake.bodies.get(0), "GET 请求");
        String dashed = "069a79f4-44e9-4726-a5be-fca90e38aaf5";
        assertEquals(Optional.of("Notch"), new Fake().reply(200, profile(dashed.toUpperCase(Locale.ROOT), "Notch")).nameOf(ID));
    }

    @Test
    void missingAccountIsEmptyWithoutFallback() {
        for (int status : new int[]{404, 204}) {
            var fake = new Fake().reply(status, "");
            assertEquals(Optional.empty(), fake.nameOf(ID));
            assertEquals(1, fake.urls.size());
        }
    }

    @Test
    void rateLimitFallsBackToSecondEndpoint() {
        var fake = new Fake().reply(429, "").reply(200, profile(ID, "Notch"));
        assertEquals(Optional.of("Notch"), fake.nameOf(ID));
        assertEquals(List.of(LOOKUP + ID, SESSION + ID), fake.urls);
        var both = new Fake().reply(429, "").reply(429, "");
        assertThrows(IllegalStateException.class, () -> both.nameOf(ID));
        assertEquals(2, both.urls.size());
        assertEquals(Optional.empty(), new Fake().reply(429, "").reply(404, "").nameOf(ID));
    }

    @Test
    void mismatchingIdOrMalformedBodyIsRejected() {
        for (String bad : new String[]{profile(OTHER, "jeb_"), "not json{", "", "{}", "{\"id\":\"" + ID + "\"}",
                profile(ID, "bad name"), profile(ID, "ElevenChars_17chr"), profile("123", "Notch")}) {
            var both = new Fake().reply(200, bad).reply(200, bad);
            assertThrows(IllegalStateException.class, () -> both.nameOf(ID), bad);
            assertEquals(2, both.urls.size(), bad);
            assertEquals(Optional.of("Notch"), new Fake().reply(200, bad).reply(200, profile(ID, "Notch")).nameOf(ID), bad);
        }
    }

    @Test
    void ioErrorFallsBackThenFails() {
        assertEquals(Optional.of("Notch"), new Fake().broken().reply(200, profile(ID, "Notch")).nameOf(ID));
        var down = new Fake().broken().broken();
        assertThrows(IllegalStateException.class, () -> down.nameOf(ID));
        assertEquals(2, down.urls.size());
        assertThrows(IllegalStateException.class, () -> new Fake().broken().ownersOf(List.of("Notch")));
    }

    @Test
    void bulkParsesOwnersByLowerCaseName() throws Exception {
        var fake = new Fake().reply(200, "[" + profile(ID, "Notch") + "," + profile(OTHER, "Jeb_") + "]");
        var owners = fake.ownersOf(List.of("notch", "jeb_", "nobody"));
        assertEquals(Map.of("notch", new OfficialNames.Owner(ID, "Notch"), "jeb_", new OfficialNames.Owner(OTHER, "Jeb_")), owners);
        assertEquals(List.of(LOOKUP + "bulk/byname"), fake.urls);
        assertEquals(List.of("notch", "jeb_", "nobody"), List.of(new ObjectMapper().readValue(fake.bodies.get(0), String[].class)));
        assertTrue(new Fake().reply(200, "[]").ownersOf(List.of("nobody")).isEmpty());
    }

    @Test
    void bulkRejectsBadReplies() {
        for (var fake : List.of(new Fake().reply(429, ""), new Fake().reply(404, ""), new Fake().reply(200, "{}"),
                new Fake().reply(200, "oops{"), new Fake().reply(200, ""), new Fake().reply(200, "[{\"name\":\"Notch\"}]"))) {
            assertThrows(IllegalStateException.class, () -> fake.ownersOf(List.of("Notch")));
        }
        var unused = new Fake();
        assertThrows(IllegalArgumentException.class, () -> unused.ownersOf(Collections.nCopies(OfficialNames.BATCH + 1, "Notch")));
        assertTrue(unused.urls.isEmpty());
    }
}

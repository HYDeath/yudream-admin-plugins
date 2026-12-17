package online.yudream.base.plugin.skin.infrastructure.official;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MojangNameLookupTest {

    @Test
    void cachesHitsMissesAndKeepsLastResultDuringOutage() {
        var clock = new AtomicLong(1000);
        var calls = new AtomicInteger();
        var next = new AtomicReference<Map.Entry<Integer, String>>(Map.entry(200, "{\"id\":\"069a79f444e94726a5befca90e38aaf5\",\"name\":\"Notch\"}"));
        var lookup = new MojangNameLookup(name -> {
            calls.incrementAndGet();
            var value = next.get();
            if (value == null) throw new java.io.IOException("down");
            return value;
        }, clock::get);
        assertEquals("069a79f444e94726a5befca90e38aaf5", lookup.lookup("Notch").uuid());
        assertEquals("069a79f444e94726a5befca90e38aaf5", lookup.lookup("notch").uuid());
        assertEquals(1, calls.get());
        clock.addAndGet(MojangNameLookup.CACHE_MS + 1);
        next.set(null);
        var stale = lookup.lookup("Notch");
        assertTrue(stale.known());
        assertEquals("069a79f444e94726a5befca90e38aaf5", stale.uuid());
        next.set(Map.entry(204, ""));
        var unknownUser = lookup.lookup("NoSuchPlayer123");
        assertTrue(unknownUser.known());
        assertNull(unknownUser.uuid());
        next.set(null);
        assertFalse(lookup.lookup("Brand_New").known());
        assertNull(lookup.lookup("bad name!").uuid());
    }
}

package online.yudream.base.plugin.minecraft.infrastructure.launcher;

import online.yudream.base.plugin.minecraft.application.dto.MinecraftEndpointStatusDTO;
import online.yudream.base.plugin.minecraft.application.dto.MinecraftServerDTO;
import online.yudream.base.plugin.minecraft.application.dto.MinecraftServerStatusDTO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MinecraftServerLinesTest {

    private static final long NOW = 1_800_000_000_000L;

    private static MinecraftEndpointStatusDTO status(String id, String state, long checkedAt) {
        return new MinecraftEndpointStatusDTO(id, state, 1, 20, "1.21", 770, "ONLINE".equals(state) ? 42L : null,
                "", null, null, List.of(), checkedAt);
    }

    private static MinecraftServerDTO server() {
        var a = new MinecraftServerDTO.EndpointDTO("a", "电信", "a.example.com", 0, "JAVA", true, true, 0, true);
        var b = new MinecraftServerDTO.EndpointDTO("b", "备用", "b.example.net", 25566, "JAVA", false, true, 2, false);
        var c = new MinecraftServerDTO.EndpointDTO("c", "联通", "c.example.com", 0, "JAVA", false, true, 1, true);
        var off = new MinecraftServerDTO.EndpointDTO("d", "停用", "d.example.com", 0, "JAVA", false, false, 3, false);
        var st = new MinecraftServerStatusDTO("s", "ONLINE", 1, 20, List.of(
                status("a", "ONLINE", NOW - 30_000), status("b", "OFFLINE", NOW - 30_000),
                status("c", "ONLINE", NOW - 10 * 60_000)), NOW - 30_000);
        return new MinecraftServerDTO("s", "测试服", "", true, 0, List.of(b, off, c, a), List.of(), null, st,
                null, null, 0, 0, false);
    }

    @Test
    void lineViewsAreOrderedWithHealthAndPublicFlag() {
        List<Map<String, Object>> lines = MinecraftYmclContributionProvider.lineViews(server(), NOW);
        assertEquals(List.of("a", "c", "b"), lines.stream().map(line -> line.get("id")).toList(), "primary first, then sort; disabled dropped");
        assertEquals(List.of(0, 1, 2), lines.stream().map(line -> line.get("priority")).toList());
        assertEquals("up", lines.get(0).get("health"));
        assertEquals(42L, lines.get(0).get("ping"));
        assertEquals("unknown", lines.get(1).get("health"), "status older than 3 checks is unknown");
        assertNull(lines.get(1).get("ping"));
        assertEquals("down", lines.get(2).get("health"));
        assertEquals(false, lines.get(2).get("public"));
        assertEquals("b.example.net:25566", lines.get(2).get("address"));
        assertEquals(NOW - 30_000, lines.get(2).get("checkedAt"));
    }

    @Test
    void lineWithoutStatusIsUnknown() {
        var only = new MinecraftServerDTO.EndpointDTO("x", "新线路", "x.example.com", 0, "JAVA", true, true, 0, true);
        var dto = new MinecraftServerDTO("s", "n", "", true, 0, List.of(only), List.of(), null, null, null, null, 0, 0, false);
        var line = MinecraftYmclContributionProvider.lineViews(dto, NOW).getFirst();
        assertEquals("unknown", line.get("health"));
        assertNull(line.get("checkedAt"));
    }

    @Test
    void publicLinesOnlyDropsPrivateLinesAndTheirStatus() {
        MinecraftServerDTO view = server().publicLinesOnly();
        assertTrue(view.endpoints().stream().allMatch(MinecraftServerDTO.EndpointDTO::publicLine));
        assertFalse(view.endpoints().stream().anyMatch(e -> e.host().equals("b.example.net")));
        assertFalse(view.status().endpoints().stream().anyMatch(s -> s.endpointId().equals("b")));
        assertEquals(2, view.status().endpoints().size());
    }

    @Test
    void legacyEndpointsDefaultToPublic() {
        var legacy = new MinecraftServerDTO.EndpointDTO("a", "默认线路", "a.example.com", 0, "JAVA", true, true, 0);
        assertTrue(legacy.publicLine());
        var dto = new MinecraftServerDTO("s", "n", "", true, 0, List.of(legacy), List.of(), null, null, null, null, 0, 0, false);
        assertSame(dto, dto.publicLinesOnly());
    }
}

package online.yudream.base.plugin.ymcl.interfaces.controller;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class YmclMipLinesTest {

    private static Map<String, Object> line(String id, String address, Boolean isPublic, int priority) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("id", id);
        line.put("address", address);
        if (isPublic != null) line.put("public", isPublic);
        line.put("priority", priority);
        return line;
    }

    private static Map<String, Object> view(List<Map<String, Object>> lines, String mcAddress) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("serverId", "s");
        view.put("mcAddress", mcAddress);
        view.put("endpoints", lines);
        return view;
    }

    @Test
    void untrustedCallerSeesOnlyPublicLinesAndMcAddressFollows() {
        var v = view(List.of(line("hidden", "secret.example.net", false, 0), line("pub", "pub.example.com", true, 1)),
                "secret.example.net");
        var out = YmclMipController.lines(v, false);
        List<?> lines = (List<?>) out.get("endpoints");
        assertEquals(1, lines.size());
        assertEquals("pub", ((Map<?, ?>) lines.getFirst()).get("id"));
        assertEquals(0, ((Map<?, ?>) lines.getFirst()).get("priority"));
        assertEquals("pub.example.com", out.get("mcAddress"));
        assertFalse(out.toString().contains("secret.example.net"));
    }

    @Test
    void approvedCallerSeesEveryLineInOrder() {
        var v = view(List.of(line("a", "a.example.com", true, 0), line("b", "b.example.net", false, 1)), "a.example.com");
        var out = YmclMipController.lines(v, true);
        assertEquals(List.of("a", "b"), ((List<?>) out.get("endpoints")).stream().map(l -> ((Map<?, ?>) l).get("id")).toList());
        assertEquals("a.example.com", out.get("mcAddress"));
    }

    @Test
    void noPublicLineMeansNoAddress() {
        var out = YmclMipController.lines(view(List.of(line("b", "b.example.net", false, 0)), "b.example.net"), false);
        assertTrue(((List<?>) out.get("endpoints")).isEmpty());
        assertNull(out.get("mcAddress"));
    }

    @Test
    void legacyLinesWithoutFlagArePublic() {
        var out = YmclMipController.lines(view(List.of(line("a", "a.example.com", null, 0)), "a.example.com"), false);
        assertEquals(1, ((List<?>) out.get("endpoints")).size());
    }
}

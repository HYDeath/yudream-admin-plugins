package online.yudream.base.plugin.ymclcontent.interfaces.controller;

import online.yudream.base.plugin.ymclcontent.application.service.UpdatePlatformService;
import online.yudream.base.plugin.ymclcontent.domain.UpdateRelease;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class UpdatePublicControllerTest {
    @Test
    void emptyChannelReturnsNullVersionAndNoUpdate() {
        var controller = new UpdatePublicController(new UpdatePlatformService(null, null) {
            @Override
            public List<UpdateRelease> listReleases() {
                return List.of();
            }
        });
        var latest = controller.latest(null);
        var payload = assertInstanceOf(Map.class, latest.body());
        assertEquals("release", payload.get("channel"));
        assertTrue(payload.containsKey("version"));
        assertNull(payload.get("version"));
        assertEquals(200, latest.status());
        assertEquals(204, controller.manifest(null).status());
    }
}

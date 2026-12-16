package online.yudream.base.plugin.skin.infrastructure.official;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PremiumSkinResolverParseTest {

    @Test
    void parsesSessionServerProfile() throws Exception {
        String textures = "{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/abc\",\"metadata\":{\"model\":\"slim\"}},"
                + "\"CAPE\":{\"url\":\"http://textures.minecraft.net/texture/cape1\"}}}";
        String body = "{\"id\":\"069a79f444e94726a5befca90e38aaf5\",\"name\":\"Notch\",\"properties\":[{\"name\":\"textures\",\"value\":\""
                + Base64.getEncoder().encodeToString(textures.getBytes(StandardCharsets.UTF_8)) + "\"}]}";
        var fetched = PremiumSkinResolver.parseProfile(body);
        assertEquals("Notch", fetched.name());
        assertEquals("https://textures.minecraft.net/texture/abc", fetched.skinUrl());
        assertEquals("slim", fetched.skinModel());
        assertEquals("https://textures.minecraft.net/texture/cape1", fetched.capeUrl());
    }

    @Test
    void profileWithoutTexturesHasNoSkin() throws Exception {
        var fetched = PremiumSkinResolver.parseProfile("{\"id\":\"x\",\"name\":\"N\",\"properties\":[]}");
        assertNull(fetched.skinUrl());
        assertEquals("069a79f444e94726a5befca90e38aaf5", PremiumSkinResolver.normalize("069A79F4-44E9-4726-A5BE-FCA90E38AAF5"));
        assertNull(PremiumSkinResolver.normalize("nope"));
    }
}

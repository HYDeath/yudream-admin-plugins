package online.yudream.base.plugin.skin.interfaces.controller;

import online.yudream.base.plugin.skin.bootstrap.YuDreamSkinPlugin;
import online.yudream.base.plugin.skin.interfaces.http.YuDreamSkinHttpFacade;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

public class YuDreamSkinPublicController {

    private final YuDreamSkinHttpFacade http;

    public YuDreamSkinPublicController(YuDreamSkinHttpFacade http) {
        this.http = http;
    }

    @PluginHttpEndpoint(method = "GET", path = "/status", permission = YuDreamSkinPlugin.VIEW_PERMISSION)
    public PluginHttpResponse status() {
        return http.status();
    }

    @PluginHttpEndpoint(method = "GET", path = "/textures", permission = YuDreamSkinPlugin.VIEW_PERMISSION)
    public PluginHttpResponse textures(PluginHttpRequest request) {
        return http.textures(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/textures/{hash}", wrapResult = false)
    public PluginHttpResponse textureContent(PluginHttpRequest request) {
        return http.textureContent(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/textures/{hash}/render", wrapResult = false)
    public PluginHttpResponse textureRender(PluginHttpRequest request) {
        return http.textureRender(request);
    }

    /** 游戏端进服皮肤（YGLogin）：公开只读，签名材质本身即公开数据。 */
    @PluginHttpEndpoint(method = "GET", path = "/game-textures/{uuid}", wrapResult = false)
    public PluginHttpResponse gameTextures(PluginHttpRequest request) {
        return http.gameTextures(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/csl/{name}", wrapResult = false)
    public PluginHttpResponse customSkinProfile(PluginHttpRequest request) {
        return http.customSkinProfile(request);
    }
}

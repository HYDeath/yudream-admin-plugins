package online.yudream.base.plugin.skin.interfaces.controller;

import online.yudream.base.plugin.skin.bootstrap.YuDreamSkinPlugin;
import online.yudream.base.plugin.skin.interfaces.http.YuDreamSkinHttpFacade;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

public class YuDreamSkinUserController {

    private final YuDreamSkinHttpFacade http;

    public YuDreamSkinUserController(YuDreamSkinHttpFacade http) {
        this.http = http;
    }

    @PluginHttpEndpoint(method = "GET", path = "/me", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse me(PluginHttpRequest request) {
        return http.me(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/players", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse myPlayers(PluginHttpRequest request) {
        return http.myPlayers(request);
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/players", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse createMyPlayer(PluginHttpRequest request) {
        return http.createMyPlayer(request);
    }

    @PluginHttpEndpoint(method = "PUT", path = "/me/players/{name}/name", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse renameMyPlayer(PluginHttpRequest request) {
        return http.renameMyPlayer(request);
    }

    @PluginHttpEndpoint(method = "PUT", path = "/me/players/{name}/textures", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse assignMyTextures(PluginHttpRequest request) {
        return http.assignMyTextures(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/players/{name}/game-login", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse myGameLogin(PluginHttpRequest request) {
        return http.myGameLogin(request);
    }

    @PluginHttpEndpoint(method = "PUT", path = "/me/players/{name}/game-login", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse updateMyGameLogin(PluginHttpRequest request) {
        return http.updateMyGameLogin(request);
    }

    @PluginHttpEndpoint(method = "PUT", path = "/me/default-player", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse saveMyDefaultPlayer(PluginHttpRequest request) {
        return http.saveMyDefaultPlayer(request);
    }

    @PluginHttpEndpoint(method = "DELETE", path = "/me/players/{name}", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse deleteMyPlayer(PluginHttpRequest request) {
        return http.deleteMyPlayer(request);
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/textures", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse uploadMyTexture(PluginHttpRequest request) {
        return http.uploadMyTexture(request);
    }

    @PluginHttpEndpoint(method = "PUT", path = "/me/textures/{hash}", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse updateMyTexture(PluginHttpRequest request) {
        return http.updateMyTexture(request);
    }

    @PluginHttpEndpoint(method = "DELETE", path = "/me/textures/{hash}", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse deleteMyTexture(PluginHttpRequest request) {
        return http.deleteMyTexture(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/closet", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse myCloset(PluginHttpRequest request) {
        return http.myCloset(request);
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/closet", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse saveMyClosetItem(PluginHttpRequest request) {
        return http.saveMyClosetItem(request);
    }

    @PluginHttpEndpoint(method = "PUT", path = "/me/closet/{id}", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse renameMyClosetItem(PluginHttpRequest request) {
        return http.renameMyClosetItem(request);
    }

    @PluginHttpEndpoint(method = "DELETE", path = "/me/closet/{id}", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse deleteMyClosetItem(PluginHttpRequest request) {
        return http.deleteMyClosetItem(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/gallery", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse gallery(PluginHttpRequest request) {
        return http.gallery(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/uploads", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse myUploads(PluginHttpRequest request) {
        return http.myUploads(request);
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/players/{name}/apply", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse applyMyTexture(PluginHttpRequest request) {
        return http.applyMyTexture(request);
    }

    @PluginHttpEndpoint(method = "PUT", path = "/me/players/{name}/skin-source", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse updateMySkinSource(PluginHttpRequest request) {
        return http.updateMySkinSource(request);
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/players/{name}/official-refresh", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse refreshMyOfficialSkin(PluginHttpRequest request) {
        return http.refreshMyOfficialSkin(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/game-textures", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse myGameTextures(PluginHttpRequest request) {
        return http.myGameTextures(request);
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/game-textures/retry", permission = YuDreamSkinPlugin.USER_PERMISSION)
    public PluginHttpResponse retryMyGameTexture(PluginHttpRequest request) {
        return http.retryMyGameTexture(request);
    }
}

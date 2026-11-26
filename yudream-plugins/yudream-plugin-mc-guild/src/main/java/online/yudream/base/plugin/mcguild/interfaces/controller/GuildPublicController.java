package online.yudream.base.plugin.mcguild.interfaces.controller;

import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.mcguild.application.service.GuildLogoService;
import online.yudream.base.plugin.mcguild.application.service.GuildQueryService;
import online.yudream.base.plugin.mcguild.application.service.GuildSettingsService;
import online.yudream.base.plugin.mcguild.interfaces.support.HttpSupport;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

/**
 * 对外公开面（/public/**）：公会总览、详情、排行榜与 LOGO。
 *
 * <p>这些端点的 permission 全部留空——官网首页与公会页需要匿名访问。
 * 公开面只暴露公会展示数据，绝不包含绑定信息、审核记录或用户 ID。</p>
 */
public class GuildPublicController {

    private final GuildQueryService query;
    private final GuildLogoService logos;
    private final GuildSettingsService settings;

    public GuildPublicController(GuildQueryService query, GuildLogoService logos, GuildSettingsService settings) {
        this.query = query;
        this.logos = logos;
        this.settings = settings;
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/meta")
    public PluginHttpResponse meta() {
        return PluginHttpResponse.ok(query.meta());
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/guilds")
    public PluginHttpResponse guilds(PluginHttpRequest request) {
        return PluginHttpResponse.ok(query.list(HttpSupport.query(request, "keyword"),
                HttpSupport.query(request, "sort"), HttpSupport.page(request), HttpSupport.size(request, 20)));
    }

    /** 排行榜：官网首页取前 N，排行榜页可取更多；sort=level|members|contribution|created。 */
    @PluginHttpEndpoint(method = "GET", path = "/public/rankings")
    public PluginHttpResponse rankings(PluginHttpRequest request) {
        int limit = HttpSupport.number(request, "limit", 10);
        return PluginHttpResponse.ok(Map.of("records", query.ranking(HttpSupport.query(request, "sort"), limit)));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/guilds/{guildId}")
    public PluginHttpResponse guild(PluginHttpRequest request) {
        String guildId = HttpSupport.path(request, 2);
        if (guildId.isEmpty()) {
            return HttpSupport.badRequest("缺少公会 id");
        }
        var detail = query.detail(guildId, "");
        if (detail == null) {
            return HttpSupport.notFound("公会不存在或已被同步删除");
        }
        return PluginHttpResponse.ok(detail);
    }

    /** LOGO 读取：允许匿名（官网要显示），带长缓存与 ETag。 */
    @PluginHttpEndpoint(method = "GET", path = "/public/guilds/{guildId}/logo")
    public PluginHttpResponse logo(PluginHttpRequest request) {
        String guildId = HttpSupport.path(request, 2);
        if (guildId.isEmpty()) {
            return HttpSupport.notFound("公会不存在");
        }
        return logos.read(guildId).map(file -> {
            Map<String, String> headers = new java.util.LinkedHashMap<>();
            headers.put("Cache-Control", "public, max-age=3600");
            if (!file.etag().isEmpty()) {
                headers.put("ETag", "\"" + file.etag() + "\"");
            }
            headers.put("X-Content-Type-Options", "nosniff");
            return new PluginHttpResponse(200, headers, file.contentType(), file.data(), false);
        }).orElseGet(() -> HttpSupport.notFound("该公会还没有上传 LOGO"));
    }

    /** 公开的排序项与术语，供前端下拉与列头使用。 */
    @PluginHttpEndpoint(method = "GET", path = "/public/options")
    public PluginHttpResponse options() {
        var settingsValue = settings.settings();
        return PluginHttpResponse.ok(Map.of(
                "sorts", List.of(
                        Map.of("value", "level", "label", "等级"),
                        Map.of("value", "members", "label", "成员数"),
                        Map.of("value", "contribution", "label", "贡献"),
                        Map.of("value", "created", "label", "创建时间")),
                "terms", settingsValue.terms(),
                "defaultSort", settingsValue.defaultSort()));
    }
}

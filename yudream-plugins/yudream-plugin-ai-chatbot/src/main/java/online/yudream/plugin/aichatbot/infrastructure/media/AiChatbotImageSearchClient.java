package online.yudream.plugin.aichatbot.infrastructure.media;

import online.yudream.plugin.aichatbot.application.dto.AiChatbotMediaSettings;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class AiChatbotImageSearchClient {
    private final AiChatbotRemoteClient remote;
    public record Hit(String url, String title, String sourceUrl, String license) { }
    public AiChatbotImageSearchClient(AiChatbotRemoteClient remote) { this.remote = remote; }

    public List<Hit> search(AiChatbotMediaSettings settings, String query) {
        if (!settings.imageSearchEnabled()) throw new IllegalArgumentException("管理员尚未开启图片搜索");
        List<Hit> hits = new ArrayList<>();
        if ("searxng".equals(settings.searchProvider())) {
            String endpoint = settings.searchEndpoint().replaceAll("/+$", "");
            var response = remote.getJson(endpoint + "/search?format=json&categories=images&safesearch=2&q=" + encode(query));
            for (var result : response.path("results")) {
                String url = result.path("img_src").asText("");
                if (!url.isBlank()) hits.add(new Hit(url, clean(result.path("title").asText("图片")), result.path("url").asText(""), "请参阅来源页面"));
                if (hits.size() >= 5) break;
            }
        } else {
            var response = remote.getJson("https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search"
                    + "&gsrnamespace=6&gsrlimit=5&prop=imageinfo&iiprop=url%7Cmime%7Cextmetadata&iiurlwidth=1024&gsrsearch=" + encode(query + " filetype:bitmap"));
            for (var page : response.path("query").path("pages")) {
                var info = page.path("imageinfo").path(0);
                if (!info.path("mime").asText().matches("image/(png|jpeg|gif)")) continue;
                String url = info.path("thumburl").asText(info.path("url").asText(""));
                if (!url.isBlank()) hits.add(new Hit(url, clean(page.path("title").asText("图片").replaceFirst("^File:", "")),
                        info.path("descriptionurl").asText(""), clean(info.path("extmetadata").path("LicenseShortName").path("value").asText("见来源页面"))));
            }
        }
        return hits.stream().limit(5).toList();
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String clean(String value) { String plain = value.replaceAll("<[^>]*>", "").strip(); return plain.substring(0, Math.min(plain.length(), 160)); }
}

package online.yudream.plugin.aichatbot.infrastructure.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.Evidence;
import online.yudream.plugin.aichatbot.application.service.AiChatbotKnowledgeService;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient;
import org.w3c.dom.Element;

import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;

/** Java 内置采集；平台适配参考 DailyHotApi (MIT)，许可随 JAR 分发。 */
public class AiChatbotKnowledgeWebClient implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String UA = "Mozilla/5.0 (compatible; YuDream-GroupMemory/1.9; +https://yudream.online)";
    public static final Set<String> SOURCES = Set.of("weibo", "tieba", "douyin", "bilibili");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Transport transport;
    public record Response(int status, Map<String, List<String>> headers, byte[] body) { }
    @FunctionalInterface public interface Transport { Response get(String url, Map<String, String> headers); }
    public record Candidate(String source, String id, String title, String description, String url) { }
    public AiChatbotKnowledgeWebClient() { transport = this::request; }
    public AiChatbotKnowledgeWebClient(Transport transport) { this.transport = transport; }

    public List<Candidate> collect(String source) {
        JsonNode rows;
        switch (source) {
            case "weibo" -> rows = json("https://weibo.com/ajax/side/hotSearch", Map.of("Referer", "https://weibo.com/" )).path("data").path("realtime");
            case "tieba" -> rows = json("https://tieba.baidu.com/hottopic/browse/topicList", Map.of()).path("data").path("bang_topic").path("topic_list");
            case "douyin" -> {
                Response cookie = transport.get("https://www.douyin.com/passport/general/login_guiding_strategy/?aid=6383", Map.of());
                success(cookie);
                String csrf = cookie.headers().entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase("set-cookie"))
                        .flatMap(e -> e.getValue().stream()).map(value -> value.split(";", 2)[0])
                        .filter(value -> value.startsWith("passport_csrf_token=")).findFirst()
                        .orElseThrow(() -> new IllegalStateException("抖音临时 Cookie 不可用"));
                rows = json("https://www.douyin.com/aweme/v1/web/hot/search/list/?device_platform=webapp&aid=6383&channel=channel_pc_web&detail_list=1", Map.of("Cookie", csrf)).path("data").path("word_list");
            }
            case "bilibili" -> throw new IllegalStateException("B站自动热榜采集已停用，请使用带缓存和访问保护的按需公开查询");
            default -> throw new IllegalArgumentException("不支持的采集来源");
        }
        if (!rows.isArray() || rows.isEmpty()) throw new IllegalStateException("来源未返回有效榜单，可能已限流或改版");
        List<Candidate> result = new ArrayList<>();
        for (JsonNode row : rows) {
            String title, id, description, url;
            switch (source) {
                case "weibo" -> { title = row.path("word").asText(row.path("word_scheme").asText()); id = title; description = ""; url = "https://s.weibo.com/weibo?q=" + encode(title); }
                case "tieba" -> { title = row.path("topic_name").asText(); id = row.path("topic_id").asText(); description = row.path("topic_desc").asText(); url = row.path("topic_url").asText(); }
                case "douyin" -> { title = row.path("word").asText(); id = row.path("sentence_id").asText(); description = ""; url = "https://www.douyin.com/hot/" + id; }
                default -> { title = row.path("title").asText(); id = row.path("bvid").asText(); description = row.path("desc").asText(); url = "https://www.bilibili.com/video/" + id; }
            }
            if (title.isBlank()) continue;
            result.add(new Candidate(source, id.isBlank() ? title : id, clip(title, 150), clip(description, 1200), url));
            if (result.size() >= 30) break;
        }
        if (result.isEmpty()) throw new IllegalStateException("榜单内容为空");
        return List.copyOf(result);
    }

    /** 热榜原文和可访问解释页面作为证据；没有可用解释时仍保留带出处的待确认候选。 */
    public List<Evidence> evidence(Candidate candidate, boolean enrich, String endpoint) {
        List<Evidence> evidence = new ArrayList<>();
        evidence.add(evidence(candidate.url(), candidate.source(), candidate.title() + "\n" + candidate.description()));
        if (!enrich || "bilibili".equals(candidate.source())) return evidence;
        try {
            String body = page(candidate.url());
            if (body.length() > 80) evidence.add(evidence(candidate.url(), candidate.source(), body));
        } catch (RuntimeException ignored) { /* 动态视频页可能没有服务端正文，继续检索解释。 */ }
        try {
            for (String link : explanationLinks(candidate.title(), endpoint)) {
                if (evidence.size() >= 4) break;
                try {
                    String body = page(link);
                    if (body.length() > 80) evidence.add(evidence(link, "网页解释", body));
                } catch (RuntimeException ignored) { /* 单个页面故障不影响其他证据。 */ }
            }
        } catch (RuntimeException ignored) { /* 搜索失败不会把未经验证的模型知识写成梗释义。 */ }
        return List.copyOf(evidence);
    }

    private List<String> explanationLinks(String title, String endpoint) {
        String query = title + " 什么梗 含义 出处";
        if (endpoint != null && !endpoint.isBlank()) {
            var results = json(endpoint.replaceAll("/+$", "") + "/search?format=json&categories=general&language=zh-CN&q=" + encode(query), Map.of()).path("results");
            List<String> links = new ArrayList<>();
            for (var result : results) { String url = result.path("url").asText(); if (!url.isBlank()) links.add(url); if (links.size() >= 3) break; }
            return links;
        }
        Response response = transport.get("https://www.bing.com/search?format=rss&q=" + encode(query), Map.of());
        success(response);
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(response.body()));
            var items = document.getElementsByTagName("item"); List<String> links = new ArrayList<>();
            for (int i = 0; i < Math.min(items.getLength(), 3); i++) {
                var nodes = ((Element) items.item(i)).getElementsByTagName("link");
                if (nodes.getLength() > 0) links.add(nodes.item(0).getTextContent());
            }
            return links;
        } catch (Exception error) { throw new IllegalStateException("公开搜索返回的内容无法解析", error); }
    }

    public String page(String url) {
        String host = URI.create(url).getHost();
        if (host != null && (host.equalsIgnoreCase("bilibili.com") || host.toLowerCase(Locale.ROOT).endsWith(".bilibili.com") || host.equalsIgnoreCase("b23.tv")))
            throw new IllegalStateException("B站页面不参与后台补充抓取，请使用按需公开查询");
        Response response = transport.get(url, Map.of()); success(response);
        // Swing 的旧 HTML 解析器可能把 body 中的 style 当作普通文本，先移除原始脚本块。
        String html = new String(response.body(), StandardCharsets.UTF_8)
                .replaceAll("(?is)<(script|style|noscript)\\b[^>]*>.*?(?:</\\1\\s*>|\\z)", " ");
        StringBuilder text = new StringBuilder();
        try {
            new ParserDelegator().parse(new StringReader(html), new HTMLEditorKit.ParserCallback() {
                private int skip;
                @Override public void handleStartTag(HTML.Tag tag, MutableAttributeSet attrs, int position) { if (tag == HTML.Tag.SCRIPT || tag == HTML.Tag.STYLE) skip++; }
                @Override public void handleEndTag(HTML.Tag tag, int position) { if ((tag == HTML.Tag.SCRIPT || tag == HTML.Tag.STYLE) && skip > 0) skip--; }
                @Override public void handleText(char[] data, int position) { if (skip == 0 && text.length() < 12000) text.append(data).append(' '); }
            }, true);
        } catch (IOException error) { throw new IllegalStateException("网页正文读取失败", error); }
        return clip(text.toString().replaceAll("\\s+", " ").strip(), 6000);
    }
    private Evidence evidence(String url, String source, String text) {
        return new Evidence(AiChatbotKnowledgeService.digest(List.of(url, text)), source, clip(text, 6000), url, System.currentTimeMillis());
    }
    private JsonNode json(String url, Map<String, String> headers) {
        Response response = transport.get(url, headers); success(response);
        try { return JSON.readTree(response.body()); } catch (IOException error) { throw new IllegalStateException("来源返回的 JSON 无效", error); }
    }
    private Response request(String url, Map<String, String> headers) {
        URI uri = AiChatbotRemoteClient.publicUri(url);
        for (int hop = 0; hop < 3; hop++) {
            var builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(12)).header("User-Agent", UA).GET();
            headers.forEach(builder::header);
            try {
                var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream input = response.body()) {
                    if (response.statusCode() >= 300 && response.statusCode() < 400) {
                        URI next = AiChatbotRemoteClient.publicUri(uri.resolve(response.headers().firstValue("location").orElseThrow()).toString());
                        if (!Objects.equals(uri.getHost(), next.getHost())) headers = Map.of();
                        uri = next; continue;
                    }
                    return new Response(response.statusCode(), response.headers().map(), AiChatbotRemoteClient.bounded(input, 2 * 1024 * 1024));
                }
            } catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException("采集已中断", error); }
            catch (IOException error) { throw new IllegalStateException("采集网络请求失败：" + error.getClass().getSimpleName(), error); }
        }
        throw new IllegalStateException("来源重定向过多");
    }
    private void success(Response response) { if (response.status() < 200 || response.status() >= 300) throw new IllegalStateException("来源返回 HTTP " + response.status()); }
    private static String fileKey(String url) { int slash = url.lastIndexOf('/'), dot = url.lastIndexOf('.'); return dot > slash ? url.substring(slash + 1, dot) : ""; }
    public static String wbi(Map<String, String> parameters, String imageKey, String subKey, long timestamp) {
        int[] order = {46,47,18,2,53,8,23,32,15,50,10,31,58,3,45,35,27,43,5,49,33,9,42,19,29,28,14,39,12,38,41,13,37,48,7,16,24,55,40,61,26,17,0,1,60,51,30,4,22,25,54,21,56,59,6,63,57,62,11,36,20,34,44,52};
        String original = imageKey + subKey; if (original.length() < 64) throw new IllegalStateException("B站签名参数不可用");
        StringBuilder mixed = new StringBuilder(); for (int i : order) mixed.append(original.charAt(i));
        var values = new TreeMap<>(parameters); values.put("wts", String.valueOf(timestamp));
        String query = String.join("&", values.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue().replaceAll("[!'()*]", ""))).toList());
        try { return query + "&w_rid=" + HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest((query + mixed.substring(0, 32)).getBytes(StandardCharsets.UTF_8))); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
    public static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("%7E", "~"); }
    private static String clip(String value, int max) { return value.length() > max ? value.substring(0, max) : value; }
    @Override public void close() { http.shutdownNow(); }
}

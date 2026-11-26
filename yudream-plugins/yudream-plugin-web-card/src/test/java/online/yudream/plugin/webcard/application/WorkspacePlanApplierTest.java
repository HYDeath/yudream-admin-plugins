package online.yudream.plugin.webcard.application;

import online.yudream.plugin.webcard.domain.WebCardModels.*;
import online.yudream.plugin.webcard.domain.WebCardRepository;
import online.yudream.plugin.webcard.infrastructure.ContentParser;
import online.yudream.plugin.webcard.infrastructure.SecureWebFetcher;
import online.yudream.plugin.webcard.interfaces.JsonSupport;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static online.yudream.plugin.webcard.application.WebCardApplicationService.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkspacePlanApplierTest {
    @Test
    void keepsIndependentTemplatesAndPreviewRulesForTwoPathsOnOneHost() {
        MemoryRepository repository = new MemoryRepository();
        try (WebCardApplicationService app = app(repository)) {
            WorkspacePlanApplier applier = new WorkspacePlanApplier(repository, app, null);
            TemplateVersion news = applier.apply(plan("/news/{id}", "News", "h1"), "news");
            TemplateVersion docs = applier.apply(plan("/docs/*", "Docs", "h2"), "docs");
            assertEquals(1, repository.count(SITES));
            assertEquals(2, repository.count(TEMPLATES));
            assertNotEquals(news.templateId(), docs.templateId());
            String siteId = app.template(news.templateId()).orElseThrow().siteId();
            assertEquals(2, app.routeRules(siteId).size());
            assertEquals("/news/{id}", app.rules(siteId).orElseThrow().detailUrlPattern());
            assertEquals(news.templateId(), app.previewUrl("https://example.com/news/123").get("base64"));
            assertEquals(docs.templateId(), app.previewUrl("https://example.com/docs/start").get("base64"));
            assertEquals("News title", ((Map<?, ?>) app.previewDraftUrl(siteId, "https://example.com/news/123", news).get("fields")).get("title"));
            assertEquals("Docs title", ((Map<?, ?>) app.previewDraftUrl(siteId, "https://example.com/docs/start", docs).get("fields")).get("title"));
            assertThrows(IllegalArgumentException.class, () -> app.previewDraftUrl(siteId, "https://example.com/docs/start", news));
        }
    }

    @Test
    void revisesTheSamePathAndDoesNotReuseATemplateCopiedFromAnotherPath() {
        MemoryRepository repository = new MemoryRepository();
        try (WebCardApplicationService app = app(repository)) {
            WorkspacePlanApplier applier = new WorkspacePlanApplier(repository, app, null);
            TemplateVersion news = applier.apply(plan("/news/{id}", "News", "h1"), "news");
            Map<String, Object> docsPlan = plan("/docs/*", "Docs", "h2");
            templateMap(docsPlan).put("id", news.templateId());
            TemplateVersion docs = applier.apply(docsPlan, "docs");
            assertNotEquals(news.templateId(), docs.templateId());
            assertEquals("News", app.template(news.templateId()).orElseThrow().name());
            TemplateVersion updated = applier.apply(plan("/docs/*", "Docs revised", "h2"), "revised");
            assertEquals(docs.templateId(), updated.templateId());
            assertNotEquals(docs.id(), updated.id());
            assertEquals(docs, app.version(docs.id()).orElseThrow());
            assertEquals(2, repository.count(TEMPLATES));
            assertEquals(2, repository.count(ROUTE_RULES));
        }
    }

    @Test
    void keepsSiteCredentialsAndRedirectAllowlistWhenAddingAPublicPath() {
        MemoryRepository repository = new MemoryRepository();
        Site existing = new Site("site", "Shared site", true, List.of("example.com", "www.example.com"), AccessMode.CUSTOM_HEADERS,
                List.of("Authorization"), "encrypted-secret", SourceType.HTML, List.of("cdn.example.com"), null, 1, 1);
        repository.save(SITES, existing.id(), existing);
        try (WebCardApplicationService app = app(repository)) {
            new WorkspacePlanApplier(repository, app, null).apply(plan("/docs/*", "Docs", "h2"), "docs");
            Site saved = app.site("site").orElseThrow();
            assertEquals(AccessMode.CUSTOM_HEADERS, saved.accessMode());
            assertEquals(existing.secretRef(), saved.secretRef());
            assertEquals(existing.headerNames(), saved.headerNames());
            assertEquals(existing.hosts(), saved.hosts());
            assertEquals(existing.redirectHosts(), saved.redirectHosts());
        }
    }

    @Test
    void validatesPatternsAndTemplateOwnershipBeforeWriting() {
        MemoryRepository repository = new MemoryRepository();
        try (WebCardApplicationService app = app(repository)) {
            WorkspacePlanApplier applier = new WorkspacePlanApplier(repository, app, null);
            assertThrows(IllegalArgumentException.class, () -> applier.apply(plan("/news/{bad", "Bad", "h1"), "bad"));
            assertEquals(0, repository.count(SITES));
            repository.save(SITES, "other", new Site("other", "Other", true, List.of("other.example"), null, null, null, null, null, null, 0, 0));
            repository.save(TEMPLATES, "other-template", new Template("other-template", "other", "Other", TemplateMode.STRUCTURED, null, null, 0, 0));
            Map<String, Object> plan = plan("/news/*", "News", "h1");
            templateMap(plan).put("id", "other-template");
            assertThrows(IllegalArgumentException.class, () -> applier.apply(plan, "bad"));
            assertEquals(1, repository.count(SITES));
            assertEquals(0, repository.count(VERSIONS));
        }
    }

    @Test
    void selectsLiteralThenPlaceholderThenWildcardAndHonorsDisabledRoutes() {
        MemoryRepository repository = new MemoryRepository();
        try (WebCardApplicationService app = app(repository)) {
            WorkspacePlanApplier applier = new WorkspacePlanApplier(repository, app, null);
            TemplateVersion wildcard = applier.apply(plan("/docs/*", "All docs", "h2"), "all");
            TemplateVersion parameter = applier.apply(plan("/docs/{a_very_long_parameter_name}", "Doc", "h1"), "doc");
            TemplateVersion exact = applier.apply(plan("/docs/help", "Help", "h2"), "help");
            assertEquals(exact.templateId(), app.previewUrl("https://example.com/docs/help?lang=zh").get("base64"));
            assertEquals(parameter.templateId(), app.previewUrl("https://example.com/docs/start").get("base64"));
            assertEquals(wildcard.templateId(), app.previewUrl("https://example.com/docs/api/start").get("base64"));
            String siteId = app.template(wildcard.templateId()).orElseThrow().siteId();
            for (SiteRouteRule rule : app.routeRules(siteId)) app.saveRouteRule(new SiteRouteRule(rule.id(), siteId, rule.name(), false, rule.templateId(), rule.rules(), rule.createdAt(), rule.updatedAt()));
            assertThrows(IllegalArgumentException.class, () -> app.previewUrl("https://example.com/docs/start"));
        }
    }

    @Test
    void scheduledDiscoveryUsesEachDetailsOwnRouteAndPublishedTemplate() {
        MemoryRepository repository = new MemoryRepository();
        try (WebCardApplicationService app = app(repository)) {
            WorkspacePlanApplier applier = new WorkspacePlanApplier(repository, app, null);
            TemplateVersion news = applier.apply(plan("/news/{id}", "News", "h1"), "news");
            TemplateVersion docs = applier.apply(plan("/docs/*", "Docs", "h2"), "docs");
            TemplateVersion publishedNews = (TemplateVersion) app.preview(news.id(), Map.of()).get("version");
            TemplateVersion publishedDocs = (TemplateVersion) app.preview(docs.id(), Map.of()).get("version");
            app.publish(news.templateId(), publishedNews.id()); app.publish(docs.templateId(), publishedDocs.id());
            String siteId = app.template(news.templateId()).orElseThrow().siteId();
            long now = System.currentTimeMillis();
            // Keep delivery in cooldown so the test can inspect routing without a real messaging connection.
            repository.save(BINDINGS, "news-target", new GroupBinding("news-target", siteId, "connection", "QQ", "bot", "group", true,
                    publishedNews.id(), "", "", 86400, 0, now, now, now));
            repository.save(BINDINGS, "docs-target", new GroupBinding("docs-target", siteId, "connection", "QQ", "bot", "group", true,
                    publishedDocs.id(), "", "", 86400, 0, now, now, now));
            app.saveJob(new CrawlJob("job", siteId, "https://example.com/feed", SourceType.RSS, true, 30, 3, 1, null, 0, false, 0, 0));
            app.runDueJobs("test-node");
            List<ContentRecord> contents = repository.page(CONTENTS, 1, 10, ContentRecord.class);
            assertEquals(2, contents.size());
            assertTrue(contents.stream().anyMatch(value -> value.templateVersionId().equals(publishedNews.id()) && value.fields().get("title").equals("News title")));
            assertTrue(contents.stream().anyMatch(value -> value.templateVersionId().equals(publishedDocs.id()) && value.fields().get("title").equals("Docs title")));
            List<DeliveryRecord> deliveries = repository.page(DELIVERIES, 1, 10, DeliveryRecord.class);
            assertEquals(2, deliveries.size());
            for (DeliveryRecord delivery : deliveries) {
                ContentRecord content = repository.find(CONTENTS, delivery.contentId(), ContentRecord.class).orElseThrow();
                assertEquals(DeliveryStage.DELAYED, delivery.stage());
                assertEquals(content.templateVersionId(), delivery.templateVersionId());
                assertEquals(content.canonicalUrl().contains("/news/") ? "news-target" : "docs-target", delivery.bindingId());
            }
        }
    }

    private WebCardApplicationService app(MemoryRepository repository) {
        return WebCardApplicationService.forTesting(repository, null, (site, url, headers) -> {
            String body = url.endsWith("/feed") ? "<rss><channel><item><link>https://example.com/news/1</link></item><item><link>https://example.com/docs/start</link></item></channel></rss>"
                    : "<html><body><h1>News title</h1><h2>Docs title</h2></body></html>";
            return new SecureWebFetcher.Fetched(URI.create(url), 200, "text/html", body.getBytes(StandardCharsets.UTF_8));
        }, new ContentParser(), (version, fields) -> version.templateId());
    }

    private Map<String, Object> plan(String pattern, String name, String selector) {
        return new LinkedHashMap<>(Map.of("summary", name,
                "site", Map.of("hosts", List.of("example.com"), "name", "Example", "accessMode", "PUBLIC_HTTP"),
                "rules", Map.of("detailType", "HTML", "detailUrlPattern", pattern,
                        "fields", List.of(Map.of("name", "title", "expression", selector, "attribute", "text", "type", "TEXT", "required", true))),
                "template", new LinkedHashMap<>(Map.of("name", name, "mode", "STRUCTURED", "structuredLayout", "default", "fixture", Map.of()))));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> templateMap(Map<String, Object> plan) { return (Map<String, Object>) plan.get("template"); }

    static final class MemoryRepository implements WebCardRepository {
        private final Map<String, Map<String, Object>> values = new LinkedHashMap<>();
        private Map<String, Object> collection(String name) { return values.computeIfAbsent(name, ignored -> new LinkedHashMap<>()); }
        public <T> T save(String collection, String id, T value) { collection(collection).put(id, value); return value; }
        public <T> Optional<T> find(String collection, String id, Class<T> type) { return Optional.ofNullable(collection(collection).get(id)).map(type::cast); }
        public <T> List<T> page(String collection, int page, int size, Class<T> type) { return slice(new ArrayList<>(collection(collection).values()).stream().map(type::cast).toList(), page, size); }
        public <T> List<T> findBy(String collection, String field, Object value, int page, int size, Class<T> type) {
            return slice(collection(collection).values().stream().filter(item -> value.equals(JsonSupport.MAPPER.convertValue(item, Map.class).get(field))).map(type::cast).toList(), page, size);
        }
        public long count(String collection) { return collection(collection).size(); }
        public <T> boolean updateIfFieldAtMost(String collection, String id, String field, long maximum, T value) { save(collection, id, value); return true; }
        public void delete(String collection, String id) { collection(collection).remove(id); }
        private <T> List<T> slice(List<T> values, int page, int size) { int start = Math.min(values.size(), (page - 1) * size); return values.subList(start, Math.min(values.size(), start + size)); }
    }
}

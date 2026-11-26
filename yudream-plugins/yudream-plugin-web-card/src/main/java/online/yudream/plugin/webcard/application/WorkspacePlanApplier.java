package online.yudream.plugin.webcard.application;

import com.fasterxml.jackson.core.type.TypeReference;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.plugin.webcard.domain.DetailUrlPattern;
import online.yudream.plugin.webcard.domain.WebCardModels.*;
import online.yudream.plugin.webcard.domain.WebCardRepository;
import online.yudream.plugin.webcard.interfaces.JsonSupport;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Resolves a plan by site and exact path before changing any persisted resource. */
final class WorkspacePlanApplier {
    private final WebCardRepository repository;
    private final WebCardApplicationService app;
    private final FrameworkServices framework;

    WorkspacePlanApplier(WebCardRepository repository, WebCardApplicationService app, FrameworkServices framework) {
        this.repository = repository;
        this.app = app;
        this.framework = framework;
    }

    TemplateVersion apply(Map<String, Object> plan, String summary) {
        Map<String, Object> siteMap = map(plan.get("site"));
        Map<String, Object> templateMap = map(plan.get("template"));
        ParseRules proposed = JsonSupport.MAPPER.convertValue(plan.get("rules"), ParseRules.class);
        if (proposed.detailUrlPattern().isBlank()) throw new IllegalArgumentException("请填写子路径规则，例如 /articles/{id} 或 /*");
        DetailUrlPattern.compile(proposed.detailUrlPattern());
        List<String> hosts = JsonSupport.MAPPER.convertValue(siteMap.get("hosts"), new TypeReference<>() { });
        if (hosts == null || hosts.isEmpty()) throw new IllegalArgumentException("站点域名不能为空");

        String requestedSiteId = text(siteMap.get("id"), "");
        Site existing = requestedSiteId.isBlank() ? app.siteByHost(hosts.getFirst()).orElse(null)
                : app.site(requestedSiteId).orElseThrow(() -> new IllegalArgumentException("方案指定的站点不存在"));
        if (existing != null && !existing.matches(hosts.getFirst())) throw new IllegalArgumentException("方案域名与所选站点不一致");
        String siteId = existing == null ? UUID.randomUUID().toString() : existing.id();
        List<SiteRouteRule> routes = existing == null ? List.of() : app.routeRules(siteId);
        SiteRouteRule route = routes.stream().filter(value -> value.rules().detailUrlPattern().equals(proposed.detailUrlPattern())).findFirst().orElse(null);
        Template oldTemplate = resolveTemplate(siteId, templateMap, route, routes, proposed);
        String templateId = oldTemplate == null ? UUID.randomUUID().toString() : oldTemplate.id();
        long now = System.currentTimeMillis();
        List<String> redirects = JsonSupport.MAPPER.convertValue(siteMap.getOrDefault("redirectHosts", List.of()), new TypeReference<>() { });
        // Access credentials and host allowlists belong to the shared site. Adding a path must preserve them.
        List<String> effectiveHosts = existing == null ? hosts : java.util.stream.Stream.concat(existing.hosts().stream(), hosts.stream()).distinct().toList();
        List<String> effectiveRedirects = existing == null ? redirects : java.util.stream.Stream.concat(existing.redirectHosts().stream(), redirects.stream()).distinct().toList();
        AccessMode access = existing != null && existing.accessMode() == AccessMode.CUSTOM_HEADERS
                ? existing.accessMode() : AccessMode.valueOf(text(siteMap.get("accessMode"), "PUBLIC_HTTP"));
        app.saveSite(new Site(siteId, text(siteMap.get("name"), hosts.getFirst()), existing == null ? bool(siteMap.get("enabled"), true) : existing.enabled(), effectiveHosts,
                access, existing == null ? List.of() : existing.headerNames(), existing == null ? null : existing.secretRef(),
                SourceType.valueOf(text(siteMap.get("responseType"), "HTML")), effectiveRedirects,
                existing == null ? null : existing.defaultTemplateId(), existing == null ? now : existing.createdAt(), now), null);

        ParseRules rules = new ParseRules(siteId, proposed.detailType(), proposed.fields(), proposed.listExpression(),
                proposed.listLinkAttribute(), proposed.jsonItemsPath(), proposed.canonicalField(), proposed.contentKeyField(), proposed.detailUrlPattern());
        TemplateMode mode = TemplateMode.valueOf(text(templateMap.get("mode"), "STRUCTURED"));
        Template template = app.saveTemplate(new Template(templateId, siteId, text(templateMap.get("name"), "网站卡片"), mode,
                null, null, now, now));
        TemplateVersion version = app.saveVersion(new TemplateVersion(null, template.id(), 0, rules, mode,
                text(templateMap.get("structuredLayout"), "default"), text(templateMap.get("html"), ""), text(templateMap.get("css"), ""),
                JsonSupport.MAPPER.convertValue(templateMap.getOrDefault("fixture", Map.of()), new TypeReference<>() { }),
                "AGENT", summary, false, now));
        app.saveRouteRule(new SiteRouteRule(route == null ? UUID.randomUUID().toString() : route.id(), siteId,
                template.name(), route == null || route.enabled(), template.id(), rules, route == null ? now : route.createdAt(), now));
        if (plan.get("binding") instanceof Map<?, ?> binding) saveBinding(siteId, version, map(binding), now);
        if (plan.get("job") instanceof Map<?, ?> job) saveJob(siteId, map(job), now);
        return version; // Agent proposals always create drafts; publishing uses the template management endpoint.
    }

    private Template resolveTemplate(String siteId, Map<String, Object> plan, SiteRouteRule route,
                                     List<SiteRouteRule> routes, ParseRules rules) {
        String requested = text(plan.get("id"), "");
        Template explicit = requested.isBlank() ? null : app.template(requested)
                .orElseThrow(() -> new IllegalArgumentException("方案指定的模板不存在"));
        if (explicit != null && !siteId.equals(explicit.siteId())) throw new IllegalArgumentException("模板不属于方案站点");
        Template selected = route != null && !route.templateId().isBlank()
                ? app.template(route.templateId()).orElse(null) : explicit;
        if (selected == null) return null;
        if (!siteId.equals(selected.siteId())) throw new IllegalArgumentException("子路径模板不属于方案站点");
        String templateId = selected.id();
        if (routes.stream().anyMatch(value -> value.templateId().equals(templateId) && (route == null || !value.id().equals(route.id())))) return null;
        // A model may copy the old path's template ID when proposing a new path.
        if (route == null) {
            ParseRules previous = java.util.Optional.ofNullable(selected.draftVersionId()).flatMap(app::version)
                    .map(TemplateVersion::parseRules).orElse(null);
            if (previous != null && !previous.detailUrlPattern().equals(rules.detailUrlPattern())) return null;
        }
        return selected;
    }

    private void saveBinding(String siteId, TemplateVersion version, Map<String, Object> input, long now) {
        String connection = text(input.get("connectionId"), ""), channel = text(input.get("channelId"), "");
        if (connection.isBlank() || channel.isBlank()) throw new IllegalArgumentException("请选择定时推送连接和目标群");
        var option = framework.messaging().connections().stream().filter(value -> value.id().equals(connection)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("推送连接不存在"));
        GroupBinding old = repository.findBy(WebCardApplicationService.BINDINGS, "siteId", siteId, 1, 200, GroupBinding.class).stream()
                .filter(value -> value.connectionId().equals(connection) && value.channelId().equals(channel))
                .filter(value -> value.templateVersionId() != null && app.version(value.templateVersionId())
                        .map(previous -> previous.templateId().equals(version.templateId())).orElse(false))
                .findFirst().orElse(null);
        app.saveBinding(new GroupBinding(old == null ? UUID.randomUUID().toString() : old.id(), siteId, connection, option.platform(), option.userId(), channel,
                bool(input.get("enabled"), true), version.id(), text(input.get("quietStart"), ""), text(input.get("quietEnd"), ""),
                number(input.get("cooldownSeconds"), 0), number(input.get("hourlyLimit"), 0), old == null ? 0 : old.lastDeliveryAt(), old == null ? now : old.createdAt(), now));
    }

    private void saveJob(String siteId, Map<String, Object> input, long now) {
        String source = text(input.get("sourceUrl"), "");
        if (source.isBlank()) throw new IllegalArgumentException("采集入口不能为空");
        CrawlJob old = repository.findBy(WebCardApplicationService.JOBS, "siteId", siteId, 1, 200, CrawlJob.class).stream()
                .filter(value -> value.sourceUrl().equals(source)).findFirst().orElse(null);
        app.saveJob(new CrawlJob(old == null ? UUID.randomUUID().toString() : old.id(), siteId, source,
                SourceType.valueOf(text(input.get("sourceType"), "RSS")), bool(input.get("enabled"), true),
                number(input.get("intervalMinutes"), 30), number(input.get("initialItemCount"), 3), old == null ? now : old.nextRunAt(),
                null, 0, old != null && old.initialized(), old == null ? now : old.createdAt(), now));
    }

    private Map<String, Object> map(Object value) { return JsonSupport.MAPPER.convertValue(value, new TypeReference<>() { }); }
    private String text(Object value, String fallback) { return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value).trim(); }
    private boolean bool(Object value, boolean fallback) { return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value)); }
    private int number(Object value, int fallback) { try { return Integer.parseInt(String.valueOf(value)); } catch (Exception ignored) { return fallback; } }
}

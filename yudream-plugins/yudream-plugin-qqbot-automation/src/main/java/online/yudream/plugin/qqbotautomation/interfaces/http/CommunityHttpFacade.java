package online.yudream.plugin.qqbotautomation.interfaces.http;

import online.yudream.base.plugin.spi.http.*;
import online.yudream.base.plugin.spi.system.security.PluginSecurityService;
import online.yudream.plugin.qqbotautomation.application.dto.CommunityReviewRequest;
import online.yudream.plugin.qqbotautomation.application.service.*;
import online.yudream.plugin.qqbotautomation.bootstrap.QqbotAutomationPlugin;
import online.yudream.plugin.qqbotautomation.interfaces.support.JsonSupport;

/** 所有跨成员记录只在独立管理面提供，操作者 ID 来自可信 principal。 */
public class CommunityHttpFacade {
    private final GroupReportService reports;
    private final GroupMessageArchiveService archive;
    private final PluginSecurityService security;
    public CommunityHttpFacade(GroupReportService reports, GroupMessageArchiveService archive, PluginSecurityService security) {
        this.reports = reports; this.archive = archive; this.security = security;
    }
    public PluginHttpResponse reports(PluginHttpRequest r) {
        authorize(r); return PluginHttpResponse.ok(reports.page(q(r,"connectionId"), q(r,"channelId"), q(r,"status"), n(r,"page",1), n(r,"size",10)));
    }
    public PluginHttpResponse detail(PluginHttpRequest r) {
        authorize(r); return PluginHttpResponse.ok(reports.detail(q(r,"connectionId"), q(r,"channelId"), q(r,"id")));
    }
    public PluginHttpResponse review(PluginHttpRequest r) {
        authorize(r);
        var body = JsonSupport.read(r.body(), CommunityReviewRequest.class);
        return PluginHttpResponse.ok(reports.review(body.connectionId(), body.channelId(), body.id(), body.action(), body.note(), r.principal().userId().toString()).join());
    }
    public PluginHttpResponse messages(PluginHttpRequest r) {
        authorize(r); return PluginHttpResponse.ok(archive.search(q(r,"connectionId"), q(r,"channelId"), q(r,"keyword"), q(r,"senderId"),
                q(r,"mentionedUserId"), q(r,"messageId"), q(r,"category"), q(r,"recalled"), n(r,"page",1), n(r,"size",10)));
    }
    public PluginHttpResponse participants(PluginHttpRequest r) {
        authorize(r); return PluginHttpResponse.ok(archive.participants(q(r,"connectionId"), q(r,"channelId")));
    }
    private void authorize(PluginHttpRequest r) {
        if (r.principal() == null || r.principal().userId() == null || security == null || !security.hasPermission(r.principal(), QqbotAutomationPlugin.MANAGE_PERMISSION))
            throw new SecurityException("没有群自动化管理权限");
    }
    private String q(PluginHttpRequest r, String key) { var values = r.query().get(key); return values == null || values.isEmpty() ? "" : values.getFirst(); }
    private int n(PluginHttpRequest r, String key, int fallback) { try { return Integer.parseInt(q(r,key)); } catch (NumberFormatException e) { return fallback; } }
}

package online.yudream.plugin.qqbotautomation.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.*;
import online.yudream.plugin.qqbotautomation.bootstrap.QqbotAutomationPlugin;
import online.yudream.plugin.qqbotautomation.interfaces.http.CommunityHttpFacade;

public class CommunityController {
    private final CommunityHttpFacade http;
    public CommunityController(CommunityHttpFacade http) { this.http = http; }
    @PluginHttpEndpoint(method="GET", path="/admin/community/reports", permission=QqbotAutomationPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse reports(PluginHttpRequest r) { return http.reports(r); }
    @PluginHttpEndpoint(method="GET", path="/admin/community/report", permission=QqbotAutomationPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse detail(PluginHttpRequest r) { return http.detail(r); }
    @PluginHttpEndpoint(method="POST", path="/admin/community/review", permission=QqbotAutomationPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse review(PluginHttpRequest r) { return http.review(r); }
    @PluginHttpEndpoint(method="GET", path="/admin/community/messages", permission=QqbotAutomationPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse messages(PluginHttpRequest r) { return http.messages(r); }
    @PluginHttpEndpoint(method="GET", path="/admin/community/participants", permission=QqbotAutomationPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse participants(PluginHttpRequest r) { return http.participants(r); }
}

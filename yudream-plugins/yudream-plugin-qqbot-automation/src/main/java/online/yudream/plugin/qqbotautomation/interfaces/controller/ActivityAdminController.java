package online.yudream.plugin.qqbotautomation.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.qqbotautomation.bootstrap.QqbotAutomationPlugin;
import online.yudream.plugin.qqbotautomation.interfaces.http.ActivityAdminHttpFacade;

public final class ActivityAdminController {
    private final ActivityAdminHttpFacade http;

    public ActivityAdminController(ActivityAdminHttpFacade http) { this.http = http; }

    @PluginHttpEndpoint(method = "GET", path = "/admin/activity/connections", permission = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION)
    public PluginHttpResponse connections() { return http.connections(); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/activity/groups", permission = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION)
    public PluginHttpResponse groups(PluginHttpRequest request) { return http.groups(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/activity/policy", permission = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION)
    public PluginHttpResponse policy(PluginHttpRequest request) { return http.policy(request); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/activity/policy", permission = QqbotAutomationPlugin.ACTIVITY_EDIT_PERMISSION)
    public PluginHttpResponse savePolicy(PluginHttpRequest request) { return http.savePolicy(request); }
    @PluginHttpEndpoint(method = "DELETE", path = "/admin/activity/policy", permission = QqbotAutomationPlugin.ACTIVITY_EDIT_PERMISSION)
    public PluginHttpResponse inherit(PluginHttpRequest request) { return http.inherit(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/activity/members", permission = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION)
    public PluginHttpResponse members(PluginHttpRequest request) { return http.members(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/activity/member-options", permission = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION)
    public PluginHttpResponse memberOptions(PluginHttpRequest request) { return http.memberOptions(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/activity/sync", permission = QqbotAutomationPlugin.ACTIVITY_EDIT_PERMISSION)
    public PluginHttpResponse sync(PluginHttpRequest request) { return http.sync(request); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/activity/members/alias", permission = QqbotAutomationPlugin.ACTIVITY_EDIT_PERMISSION)
    public PluginHttpResponse alias(PluginHttpRequest request) { return http.alias(request); }
    @PluginHttpEndpoint(method = "DELETE", path = "/admin/activity/members", permission = QqbotAutomationPlugin.ACTIVITY_PURGE_PERMISSION)
    public PluginHttpResponse clear(PluginHttpRequest request) { return http.clear(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/activity/runs", permission = QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION)
    public PluginHttpResponse runs(PluginHttpRequest request) { return http.runs(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/activity/broadcast", permission = QqbotAutomationPlugin.ACTIVITY_SEND_PERMISSION)
    public PluginHttpResponse broadcast(PluginHttpRequest request) { return http.broadcast(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/activity/reset", permission = QqbotAutomationPlugin.ACTIVITY_SEND_PERMISSION)
    public PluginHttpResponse reset(PluginHttpRequest request) { return http.reset(request); }
}

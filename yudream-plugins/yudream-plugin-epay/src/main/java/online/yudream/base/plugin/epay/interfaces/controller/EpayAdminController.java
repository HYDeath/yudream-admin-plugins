package online.yudream.base.plugin.epay.interfaces.controller;

import online.yudream.base.plugin.epay.bootstrap.EpayPlugin;
import online.yudream.base.plugin.epay.interfaces.EpayHttpFacade;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

public final class EpayAdminController {
    private final EpayHttpFacade http;
    public EpayAdminController(EpayHttpFacade http) { this.http = http; }
    @PluginHttpEndpoint(method = "GET", path = "/admin/merchants", permission = EpayPlugin.VIEW_PERMISSION)
    public PluginHttpResponse merchants(PluginHttpRequest request) { return http.merchants(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/merchants", permission = EpayPlugin.CREATE_PERMISSION)
    public PluginHttpResponse createMerchant(PluginHttpRequest request) { return http.createMerchant(request); }
    @PluginHttpEndpoint(method = "PUT", path = "/admin/merchants/{pid}", permission = EpayPlugin.EDIT_PERMISSION)
    public PluginHttpResponse updateMerchant(PluginHttpRequest request) { return http.updateMerchant(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/merchants/{pid}/key", permission = EpayPlugin.EDIT_PERMISSION)
    public PluginHttpResponse rotateKey(PluginHttpRequest request) { return http.rotateKey(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/orders", permission = EpayPlugin.VIEW_PERMISSION)
    public PluginHttpResponse orders(PluginHttpRequest request) { return http.orders(request); }
    @PluginHttpEndpoint(method = "POST", path = "/admin/orders/{tradeNo}/notify", permission = EpayPlugin.SEND_PERMISSION)
    public PluginHttpResponse retryNotification(PluginHttpRequest request) { return http.retryNotification(request); }
    @PluginHttpEndpoint(method = "GET", path = "/admin/integration", permission = EpayPlugin.VIEW_PERMISSION)
    public PluginHttpResponse integration(PluginHttpRequest request) { return http.integration(); }
}

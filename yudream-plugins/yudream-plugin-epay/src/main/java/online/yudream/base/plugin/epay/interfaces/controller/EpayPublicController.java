package online.yudream.base.plugin.epay.interfaces.controller;

import online.yudream.base.plugin.epay.interfaces.EpayHttpFacade;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

public final class EpayPublicController {
    private final EpayHttpFacade http;
    public EpayPublicController(EpayHttpFacade http) { this.http = http; }
    @PluginHttpEndpoint(method = "GET", path = "/submit.php", wrapResult = false)
    public PluginHttpResponse submitGet(PluginHttpRequest request) { return http.submit(request); }
    @PluginHttpEndpoint(method = "POST", path = "/submit.php", wrapResult = false)
    public PluginHttpResponse submitPost(PluginHttpRequest request) { return http.submit(request); }
    @PluginHttpEndpoint(method = "POST", path = "/mapi.php", wrapResult = false)
    public PluginHttpResponse apiPay(PluginHttpRequest request) { return http.apiPay(request); }
    @PluginHttpEndpoint(method = "GET", path = "/api.php", wrapResult = false)
    public PluginHttpResponse apiGet(PluginHttpRequest request) { return http.api(request); }
    @PluginHttpEndpoint(method = "POST", path = "/api.php", wrapResult = false)
    public PluginHttpResponse apiPost(PluginHttpRequest request) { return http.api(request); }
    @PluginHttpEndpoint(method = "GET", path = "/pay/{tradeNo}", wrapResult = false)
    public PluginHttpResponse checkout(PluginHttpRequest request) { return http.checkout(request); }
    @PluginHttpEndpoint(method = "POST", path = "/alipay/notify", wrapResult = false)
    public PluginHttpResponse notify(PluginHttpRequest request) { return http.alipayNotify(request); }
    @PluginHttpEndpoint(method = "GET", path = "/return", wrapResult = false)
    public PluginHttpResponse browserReturn(PluginHttpRequest request) { return http.browserReturn(request); }
}

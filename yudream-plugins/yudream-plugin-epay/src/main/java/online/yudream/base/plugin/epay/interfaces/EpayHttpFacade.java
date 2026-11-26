package online.yudream.base.plugin.epay.interfaces;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.epay.application.EpayAppService;
import online.yudream.base.plugin.epay.application.EpayCredentials;
import online.yudream.base.plugin.epay.interfaces.request.EpayMerchantRequest;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

import java.util.List;
import java.util.Map;

public final class EpayHttpFacade {
    private static final Map<String, String> PRIVATE_HEADERS = Map.of("Cache-Control", "no-store", "Referrer-Policy", "no-referrer", "X-Content-Type-Options", "nosniff");
    private static final ObjectMapper JSON = new ObjectMapper();
    private final EpayAppService service;
    private final EpayWebAssembler assembler = new EpayWebAssembler();
    public EpayHttpFacade(EpayAppService service) { this.service = service; }

    public PluginHttpResponse submit(PluginHttpRequest request) {
        try {
            Map<String, String> params = EpayParameters.read(request);
            if (params.get("return_url") == null || params.get("return_url").isBlank()) throw new IllegalArgumentException("页面支付需要 return_url");
            var order = service.createPayment(params);
            return html(200, service.checkout(order.tradeNo(), order.payToken()));
        } catch (IllegalArgumentException ex) { return html(400, "<p>" + escape(ex.getMessage()) + "</p>"); }
        catch (RuntimeException ex) { return html(503, "<p>支付渠道暂不可用，请稍后重试。</p>"); }
    }

    public PluginHttpResponse apiPay(PluginHttpRequest request) {
        try {
            var order = service.createPayment(EpayParameters.read(request));
            return raw(Map.of("code", 1, "msg", "success", "trade_no", order.tradeNo(), "payurl", service.payUrl(order)));
        } catch (IllegalArgumentException ex) { return failure(ex.getMessage()); }
        catch (RuntimeException ex) { return failure("支付渠道暂不可用，请稍后重试"); }
    }

    public PluginHttpResponse api(PluginHttpRequest request) {
        try { return raw(service.api(EpayParameters.read(request))); }
        catch (IllegalArgumentException ex) { return failure(ex.getMessage()); }
        catch (RuntimeException ex) { return failure("订单服务暂不可用，请稍后重试"); }
    }

    public PluginHttpResponse checkout(PluginHttpRequest request) {
        try {
            var params = EpayParameters.read(request);
            return html(200, service.checkout(lastSegment(request.path()), params.get("token")));
        } catch (IllegalArgumentException ex) { return html(400, "<p>" + escape(ex.getMessage()) + "</p>"); }
    }

    public PluginHttpResponse alipayNotify(PluginHttpRequest request) {
        try {
            service.handleAlipayNotify(EpayParameters.read(request));
            return text("success");
        } catch (RuntimeException ex) { return text("failure"); }
    }

    public PluginHttpResponse browserReturn(PluginHttpRequest request) {
        try {
            String url = service.returnUrl(EpayParameters.read(request).get("out_trade_no"));
            if (url != null) return new PluginHttpResponse(302, Map.of("Location", url, "Cache-Control", "no-store", "Referrer-Policy", "no-referrer"), "text/plain;charset=UTF-8", "", false);
            return html(200, "<p>支付结果确认中或未设置返回地址。请返回商户平台查看订单；商户以服务器通知为准。</p>");
        } catch (IllegalArgumentException ex) { return html(400, "<p>订单不存在或返回地址不可用。</p>"); }
    }

    public PluginHttpResponse merchants(PluginHttpRequest request) {
        String keyword = query(request, "keyword");
        return PluginHttpResponse.ok(Map.of("records", service.merchants(page(request), size(request), keyword).stream().map(assembler::merchant).toList(), "total", service.merchantCount(keyword)));
    }
    public PluginHttpResponse createMerchant(PluginHttpRequest request) {
        return issued(service.createMerchant(assembler.command(body(request, EpayMerchantRequest.class))));
    }
    public PluginHttpResponse updateMerchant(PluginHttpRequest request) {
        return PluginHttpResponse.ok(assembler.merchant(service.updateMerchant(lastSegment(request.path()), assembler.command(body(request, EpayMerchantRequest.class)))));
    }
    public PluginHttpResponse rotateKey(PluginHttpRequest request) {
        String[] segments = request.path().split("/");
        return issued(service.rotateKey(segments[segments.length - 2]));
    }
    public PluginHttpResponse orders(PluginHttpRequest request) {
        String pid = query(request, "pid");
        return PluginHttpResponse.ok(Map.of("records", service.orders(pid, page(request), size(request)).stream().map(assembler::order).toList(), "total", service.orderCount(pid)));
    }
    public PluginHttpResponse retryNotification(PluginHttpRequest request) {
        String[] segments = request.path().split("/");
        service.retryNotification(segments[segments.length - 2]);
        return PluginHttpResponse.ok(Map.of("queued", true));
    }
    public PluginHttpResponse integration() { return PluginHttpResponse.ok(service.integration()); }

    private PluginHttpResponse issued(EpayCredentials credentials) {
        return new PluginHttpResponse(200, PRIVATE_HEADERS, "application/json;charset=UTF-8",
                Map.of("merchant", assembler.merchant(credentials.merchant()), "key", credentials.key()), true);
    }
    private PluginHttpResponse raw(Object value) { return new PluginHttpResponse(200, PRIVATE_HEADERS, "application/json;charset=UTF-8", value, false); }
    private PluginHttpResponse failure(String message) { return raw(Map.of("code", -1, "msg", message)); }
    private PluginHttpResponse text(String value) { return new PluginHttpResponse(200, PRIVATE_HEADERS, "text/plain;charset=UTF-8", value, false); }
    private PluginHttpResponse html(int status, String content) {
        return new PluginHttpResponse(status, Map.of("Cache-Control", "no-store", "Referrer-Policy", "no-referrer", "X-Content-Type-Options", "nosniff", "X-Frame-Options", "DENY"),
                "text/html;charset=UTF-8", "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>支付宝收款</title></head><body>" + content + "</body></html>", false);
    }
    private static String lastSegment(String path) { return path.substring(path.lastIndexOf('/') + 1); }
    private static String escape(String value) { return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;"); }
    private static int page(PluginHttpRequest request) { return bounded(query(request, "page"), 1, 1_000_000); }
    private static int size(PluginHttpRequest request) { return bounded(query(request, "size"), 10, 100); }
    private static int bounded(String value, int fallback, int max) {
        if (value == null || value.isBlank()) return fallback;
        try { int result = Integer.parseInt(value); if (result >= 1 && result <= max) return result; }
        catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException("分页参数超出范围");
    }
    private static String query(PluginHttpRequest request, String key) {
        List<String> values = request.query().get(key);
        return values == null || values.isEmpty() ? null : values.getFirst();
    }
    private static <T> T body(PluginHttpRequest request, Class<T> type) {
        if (request.body() == null || request.body().length() > 16384) throw new IllegalArgumentException("请求体无效");
        try { return JSON.readValue(request.body(), type); }
        catch (JsonProcessingException ex) { throw new IllegalArgumentException("请求格式不正确"); }
    }
}

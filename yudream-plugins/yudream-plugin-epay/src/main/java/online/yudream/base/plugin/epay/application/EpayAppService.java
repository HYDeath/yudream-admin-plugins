package online.yudream.base.plugin.epay.application;

import online.yudream.base.plugin.alipay.api.AlipayPaymentRequest;
import online.yudream.base.plugin.alipay.api.AlipayPaymentService;
import online.yudream.base.plugin.epay.domain.CallbackPolicy;
import online.yudream.base.plugin.epay.domain.EpayMerchant;
import online.yudream.base.plugin.epay.domain.EpayOrder;
import online.yudream.base.plugin.epay.domain.EpaySignature;
import online.yudream.base.plugin.epay.infrastructure.EpayRepository;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public final class EpayAppService {
    private static final String BASE_PATH = "/api/plugins/yudream-epay";
    private static final int MAX_NOTIFY_ATTEMPTS = 12;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));
    private final EpayRepository repository;
    private final PluginSecretStore secrets;
    private final Supplier<AlipayPaymentService> alipay;
    private final FrameworkServices framework;
    private final EpayCallbackSender callback;
    private final LongSupplier clock;
    private final Set<String> sending = new HashSet<>();

    public EpayAppService(EpayRepository repository, PluginSecretStore secrets, Supplier<AlipayPaymentService> alipay,
                          FrameworkServices framework, EpayCallbackSender callback) {
        this(repository, secrets, alipay, framework, callback, System::currentTimeMillis);
    }

    public EpayAppService(EpayRepository repository, PluginSecretStore secrets, Supplier<AlipayPaymentService> alipay,
                          FrameworkServices framework, EpayCallbackSender callback, LongSupplier clock) {
        this.repository = repository;
        this.secrets = secrets;
        this.alipay = alipay;
        this.framework = framework;
        this.callback = callback;
        this.clock = clock;
    }

    public synchronized EpayCredentials createMerchant(EpayMerchantSaveCmd cmd) {
        String pid;
        do { pid = String.valueOf(RANDOM.nextLong(100_000_000_000L, 999_999_999_999L)); }
        while (repository.merchant(pid).isPresent());
        String key = randomToken();
        String ref = "epay.key." + pid + "." + UUID.randomUUID();
        EpayMerchant merchant = merchant(pid, cmd, ref, clock.getAsLong());
        secrets.put(ref, key.getBytes(StandardCharsets.UTF_8));
        try { repository.save(merchant); }
        catch (RuntimeException ex) { secrets.delete(ref); throw ex; }
        return new EpayCredentials(merchant, key);
    }

    public synchronized EpayMerchant updateMerchant(String pid, EpayMerchantSaveCmd cmd) {
        EpayMerchant current = requireMerchant(pid);
        EpayMerchantSaveCmd effective = cmd.privateCallbackAddresses() == null
                ? new EpayMerchantSaveCmd(cmd.name(), cmd.enabled(), cmd.callbackOrigins(), current.privateCallbackAddresses()) : cmd;
        return repository.save(merchant(pid, effective, current.keyRef(), current.createdAt()));
    }

    public synchronized EpayCredentials rotateKey(String pid) {
        EpayMerchant current = requireMerchant(pid);
        String key = randomToken();
        String ref = "epay.key." + pid + "." + UUID.randomUUID();
        secrets.put(ref, key.getBytes(StandardCharsets.UTF_8));
        EpayMerchant updated = new EpayMerchant(pid, current.name(), current.enabled(), current.callbackOrigins(), ref,
                current.createdAt(), clock.getAsLong(), current.privateCallbackAddresses());
        try { repository.save(updated); }
        catch (RuntimeException ex) { secrets.delete(ref); throw ex; }
        return new EpayCredentials(updated, key);
    }

    private EpayMerchant merchant(String pid, EpayMerchantSaveCmd cmd, String keyRef, long createdAt) {
        String name = text(cmd.name(), "商户名称不能为空", 100);
        if (cmd.callbackOrigins() == null || cmd.callbackOrigins().isEmpty() || cmd.callbackOrigins().size() > 20) {
            throw new IllegalArgumentException("请填写 1 至 20 个允许的回调来源");
        }
        List<String> origins = cmd.callbackOrigins().stream().map(CallbackPolicy::origin).distinct().toList();
        return new EpayMerchant(pid, name, cmd.enabled(), origins, keyRef, createdAt, clock.getAsLong(), cmd.privateCallbackAddresses());
    }

    public synchronized EpayOrder createPayment(Map<String, String> params) {
        EpayMerchant merchant = requireMerchant(params.get("pid"));
        if (!merchant.enabled() || !EpaySignature.verify(params, key(merchant.keyRef()))) {
            throw new IllegalArgumentException("商户不可用或签名错误");
        }
        String type = params.getOrDefault("type", "alipay");
        if (!type.isEmpty() && !"alipay".equals(type)) throw new IllegalArgumentException("仅支持支付宝支付");
        String outTradeNo = text(params.get("out_trade_no"), "商户订单号不能为空", 64);
        String name = text(params.get("name"), "商品名称不能为空", 127);
        if (name.getBytes(StandardCharsets.UTF_8).length > 127) throw new IllegalArgumentException("商品名称不能超过 127 字节");
        String money = params.get("money");
        if (money == null || !money.matches("[0-9]{1,8}(\\.[0-9]{1,2})?")) throw new IllegalArgumentException("金额必须为正数且最多两位小数");
        BigDecimal amount = new BigDecimal(money).setScale(2);
        if (amount.signum() <= 0) throw new IllegalArgumentException("金额必须大于零");
        String notifyUrl = CallbackPolicy.validate(params.get("notify_url"), merchant.callbackOrigins());
        String returnUrl = optional(params.get("return_url"));
        if (returnUrl != null) returnUrl = CallbackPolicy.validate(returnUrl, merchant.callbackOrigins());
        String param = params.getOrDefault("param", "");
        if (param.length() > 1024) throw new IllegalArgumentException("扩展参数过长");
        String tradeNo = EpaySignature.tradeNo(merchant.pid(), outTradeNo);
        EpayOrder existing = repository.order(tradeNo).orElse(null);
        if (existing != null) {
            if (!existing.pid().equals(merchant.pid()) || !existing.outTradeNo().equals(outTradeNo)
                    || existing.money().compareTo(amount) != 0 || !existing.name().equals(name)
                    || !existing.notifyUrl().equals(notifyUrl) || !Objects.equals(existing.returnUrl(), returnUrl)
                    || !existing.param().equals(param)) {
                throw new IllegalArgumentException("商户订单号已被不同的订单内容使用");
            }
            if (!"CREATED".equals(existing.status())) return existing;
        }
        long now = clock.getAsLong();
        EpayOrder order = existing == null ? new EpayOrder(tradeNo, merchant.pid(), outTradeNo, name, amount,
                notifyUrl, returnUrl, param, merchant.keyRef(), randomToken(), null, null, null,
                "CREATED", null, now, 0, 0, 0, 0, null) : existing;
        String base = baseUrl();
        repository.save(order);
        var result = alipay.get().createPayment(new AlipayPaymentRequest(tradeNo, amount, name, null,
                base + "/alipay/notify", base + "/return"));
        if (!tradeNo.equals(result.outTradeNo())) throw new IllegalStateException("支付宝渠道返回的订单号不一致");
        return repository.save(order.ready(result.payPayload(), result.appId(), result.sellerId()));
    }

    public synchronized void handleAlipayNotify(Map<String, String> parameters) {
        EpayOrder order = requireOrder(parameters.get("out_trade_no"));
        var notification = alipay.get().verifyNotification(parameters, order.appId(), order.sellerId());
        if (!order.tradeNo().equals(notification.outTradeNo()) || order.money().compareTo(notification.amount()) != 0) {
            throw new IllegalArgumentException("支付通知与订单不一致");
        }
        if (!notification.paid()) return;
        if (order.paid()) {
            if (!notification.tradeNo().equals(order.alipayTradeNo())) throw new IllegalArgumentException("支付交易号不一致");
            return;
        }
        if (!"PAYING".equals(order.status())) throw new IllegalArgumentException("订单尚未完成下单");
        repository.save(order.paid(notification.tradeNo(), clock.getAsLong()));
    }

    public Map<String, Object> api(Map<String, String> params) {
        EpayMerchant merchant = requireMerchant(params.get("pid"));
        if (!EpaySignature.same(key(merchant.keyRef()), params.get("key"))) throw new IllegalArgumentException("商户密钥错误");
        String act = params.get("act");
        if ("query".equals(act)) {
            return Map.of("code", 1, "pid", merchant.pid(), "active", merchant.enabled() ? 1 : 0,
                    "orders", repository.orderCount(merchant.pid()), "msg", "直连支付宝收款，无平台余额与结算");
        }
        if ("order".equals(act)) {
            String tradeNo = optional(params.get("trade_no"));
            if (tradeNo == null) tradeNo = EpaySignature.tradeNo(merchant.pid(), text(params.get("out_trade_no"), "缺少订单号", 64));
            EpayOrder order = requireOrder(tradeNo);
            if (!merchant.pid().equals(order.pid())) throw new IllegalArgumentException("订单不存在");
            Map<String, Object> response = new LinkedHashMap<>(externalOrder(order));
            response.put("code", 1);
            response.put("msg", "查询成功");
            return response;
        }
        if ("orders".equals(act)) {
            int page = integer(params.get("page"), 1, 1_000_000);
            int size = integer(params.get("limit"), 20, 50);
            return Map.of("code", 1, "msg", "查询成功", "data", repository.orders(merchant.pid(), page, size).stream().map(this::externalOrder).toList());
        }
        throw new IllegalArgumentException("不支持的操作，仅支持 query、order、orders");
    }

    public String checkout(String tradeNo, String token) {
        EpayOrder order = requireOrder(tradeNo);
        if (!EpaySignature.same(order.payToken(), token)) throw new IllegalArgumentException("支付链接无效");
        if (order.paid()) return "<p>该订单已支付，请返回商户页面查看。</p>";
        if (!requireMerchant(order.pid()).enabled()) throw new IllegalArgumentException("商户已停用");
        if (order.payPayload() == null) throw new IllegalArgumentException("订单尚未完成下单，请重新发起支付");
        return order.payPayload();
    }

    public String payUrl(EpayOrder order) {
        return baseUrl() + "/pay/" + order.tradeNo() + "?token=" + order.payToken();
    }

    /** Browser return reads durable state only. It never credits or marks an order as paid. */
    public String returnUrl(String tradeNo) {
        EpayOrder order = requireOrder(tradeNo);
        if (!order.paid() || order.returnUrl() == null) return null;
        EpayMerchant merchant = requireMerchant(order.pid());
        CallbackPolicy.validate(order.returnUrl(), merchant.callbackOrigins());
        return signedCallbackUrl(order, order.returnUrl());
    }

    public synchronized void retryNotification(String tradeNo) {
        EpayOrder order = requireOrder(tradeNo);
        if (!order.paid()) throw new IllegalArgumentException("仅已支付订单可重试通知");
        if (sending.contains(tradeNo)) throw new IllegalArgumentException("通知发送中，请稍后重试");
        repository.save(order.notification(0, clock.getAsLong(), 0, null));
    }

    public void deliverDueNotifications() {
        int sent = 0;
        for (int page = 1; !Thread.currentThread().isInterrupted(); page++) {
            List<EpayOrder> batch = repository.paidOrders(page, 100);
            for (EpayOrder order : batch) {
                if (Thread.currentThread().isInterrupted() || sent >= 20) return;
                if (deliver(order.tradeNo())) sent++;
            }
            if (batch.size() < 100) return;
        }
    }

    private boolean deliver(String tradeNo) {
        EpayOrder order;
        synchronized (this) {
            order = requireOrder(tradeNo);
            if (!order.paid() || order.notifiedAt() > 0 || order.notifyAttempts() >= MAX_NOTIFY_ATTEMPTS
                    || order.nextNotifyAt() > clock.getAsLong() || !sending.add(tradeNo)) return false;
        }
        boolean success = false;
        String error = null;
        try {
            EpayMerchant merchant = requireMerchant(order.pid());
            CallbackPolicy.validate(order.notifyUrl(), merchant.callbackOrigins());
            success = callback.send(URI.create(signedCallbackUrl(order, order.notifyUrl())), merchant.privateCallbackAddresses());
            if (!success) error = "商户未返回 success";
        } catch (Exception ex) {
            error = notificationError(ex);
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        synchronized (this) {
            try {
                long now = clock.getAsLong();
                int attempts = order.notifyAttempts() + 1;
                long delay = Math.min(3_600_000L, 30_000L << Math.min(attempts - 1, 10));
                repository.save(order.notification(attempts, success || attempts >= MAX_NOTIFY_ATTEMPTS ? 0 : now + delay,
                        success ? now : 0, error));
            } finally { sending.remove(tradeNo); }
        }
        return true;
    }

    private String notificationError(Exception error) {
        if (error instanceof EpayCallbackException || error instanceof EpayCallbackAddressException) return error.getMessage();
        if (error instanceof java.net.UnknownHostException) return "回调域名解析失败，请检查 DNS";
        if (error instanceof java.net.SocketTimeoutException) return "回调连接或响应超时";
        if (error instanceof javax.net.ssl.SSLException) return "回调 HTTPS 连接失败，请检查证书与 TLS 配置";
        if (error instanceof java.net.ConnectException) return "无法连接回调服务，请检查地址、端口与防火墙";
        if (error instanceof IllegalArgumentException) return "回调地址不在商户允许的来源内或格式不正确";
        return "通知连接失败，请检查回调服务与网络";
    }

    public Map<String, String> notificationParameters(EpayOrder order) {
        if (!order.paid()) throw new IllegalArgumentException("订单尚未支付");
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("pid", order.pid());
        parameters.put("trade_no", order.tradeNo());
        parameters.put("out_trade_no", order.outTradeNo());
        parameters.put("type", "alipay");
        parameters.put("name", order.name());
        parameters.put("money", order.money().toPlainString());
        parameters.put("trade_status", "TRADE_SUCCESS");
        parameters.put("param", order.param());
        parameters.put("sign", EpaySignature.sign(parameters, key(order.keyRef())));
        parameters.put("sign_type", "MD5");
        return parameters;
    }

    private String signedCallbackUrl(EpayOrder order, String url) {
        Map<String, String> parameters = notificationParameters(order);
        Map<String, String> signed = new LinkedHashMap<>(parameters);
        String query = URI.create(url).getRawQuery();
        if (query != null && !query.isEmpty()) {
            for (String pair : query.split("&")) {
                String[] fields = pair.split("=", 2);
                signed.put(java.net.URLDecoder.decode(fields[0], StandardCharsets.UTF_8),
                        fields.length < 2 ? "" : java.net.URLDecoder.decode(fields[1], StandardCharsets.UTF_8));
            }
        }
        parameters.put("sign", EpaySignature.sign(signed, key(order.keyRef())));
        return append(url, parameters);
    }

    public List<EpayMerchant> merchants(int page, int size, String keyword) { return repository.merchants(page, size, optional(keyword)); }
    public long merchantCount(String keyword) { return repository.merchantCount(optional(keyword)); }
    public List<EpayOrder> orders(String pid, int page, int size) { return repository.orders(optional(pid), page, size); }
    public long orderCount(String pid) { return repository.orderCount(optional(pid)); }

    public Map<String, Object> integration() {
        String base = baseUrl();
        return Map.of("baseUrl", base + "/", "submitUrl", base + "/submit.php", "apiPayUrl", base + "/mapi.php",
                "queryUrl", base + "/api.php", "type", "alipay", "signType", "MD5", "protocol", "易支付 V1");
    }

    private String baseUrl() {
        String value = framework.setting("app.web-url").or(() -> framework.setting("app.base-url"))
                .filter(s -> !s.isBlank()).orElseThrow(() -> new IllegalArgumentException("请先配置站点公开地址 app.web-url"));
        URI uri = URI.create(value.trim());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))) throw new IllegalArgumentException("站点公开地址格式不正确");
        return uri.toASCIIString().replaceAll("/+$", "") + BASE_PATH;
    }

    private EpayMerchant requireMerchant(String pid) {
        if (pid == null || !pid.matches("[0-9]{1,32}")) throw new IllegalArgumentException("商户不可用");
        return repository.merchant(pid).orElseThrow(() -> new IllegalArgumentException("商户不可用"));
    }
    private EpayOrder requireOrder(String tradeNo) {
        if (tradeNo == null || !tradeNo.matches("EP[a-f0-9]{40}")) throw new IllegalArgumentException("订单不存在");
        return repository.order(tradeNo).orElseThrow(() -> new IllegalArgumentException("订单不存在"));
    }
    private String key(String ref) {
        return secrets.get(ref).map(bytes -> new String(bytes, StandardCharsets.UTF_8))
                .orElseThrow(() -> new IllegalStateException("商户凭据不可用"));
    }
    private Map<String, Object> externalOrder(EpayOrder order) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("trade_no", order.tradeNo()); result.put("out_trade_no", order.outTradeNo());
        result.put("api_trade_no", order.alipayTradeNo() == null ? "" : order.alipayTradeNo());
        result.put("pid", order.pid()); result.put("type", "alipay"); result.put("name", order.name());
        result.put("money", order.money().toPlainString()); result.put("status", order.paid() ? 1 : 0);
        result.put("addtime", TIME.format(Instant.ofEpochMilli(order.createdAt())));
        result.put("endtime", order.paid() ? TIME.format(Instant.ofEpochMilli(order.paidAt())) : "");
        result.put("param", order.param()); result.put("buyer", "");
        return result;
    }

    private static String append(String url, Map<String, String> parameters) {
        String query = parameters.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).collect(Collectors.joining("&"));
        return url + (url.contains("?") ? (url.endsWith("?") || url.endsWith("&") ? "" : "&") : "?") + query;
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String randomToken() { byte[] bytes = new byte[16]; RANDOM.nextBytes(bytes); return HexFormat.of().formatHex(bytes); }
    private static String optional(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private static String text(String value, String message, int maxLength) {
        String text = optional(value);
        if (text == null || text.length() > maxLength || text.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException(message);
        return text;
    }
    private static int integer(String value, int fallback, int maximum) {
        if (value == null || value.isBlank()) return fallback;
        try { int parsed = Integer.parseInt(value); if (parsed >= 1 && parsed <= maximum) return parsed; }
        catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException("分页参数超出范围");
    }
}

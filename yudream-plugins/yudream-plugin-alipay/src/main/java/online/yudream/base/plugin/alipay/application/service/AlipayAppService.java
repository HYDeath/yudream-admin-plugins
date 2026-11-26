package online.yudream.base.plugin.alipay.application.service;

import online.yudream.base.plugin.alipay.application.assembler.AlipayAppAssembler;
import online.yudream.base.plugin.alipay.api.AlipayPaymentService;
import online.yudream.base.plugin.alipay.api.AlipayPaymentRequest;
import online.yudream.base.plugin.alipay.api.AlipayPaymentResult;
import online.yudream.base.plugin.alipay.api.AlipayPaymentNotification;
import online.yudream.base.plugin.alipay.application.cmd.AlipayConfigSaveCmd;
import online.yudream.base.plugin.alipay.application.cmd.AlipayRechargeCreateCmd;
import online.yudream.base.plugin.alipay.application.dto.AlipayNotifyResultDTO;
import online.yudream.base.plugin.alipay.application.dto.AlipayRechargeCreateDTO;
import online.yudream.base.plugin.alipay.domain.aggregate.AlipayRechargeOrder;
import online.yudream.base.plugin.alipay.domain.enumerate.AlipayOrderStatus;
import online.yudream.base.plugin.alipay.domain.enumerate.AlipayProductType;
import online.yudream.base.plugin.alipay.domain.valobj.AlipayConfig;
import online.yudream.base.plugin.alipay.infrastructure.repository.AlipayRepository;
import online.yudream.base.plugin.alipay.infrastructure.service.AlipayGatewayService;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.wallet.api.PluginWalletAsset;
import online.yudream.base.plugin.wallet.api.PluginWalletChangeRequest;
import online.yudream.base.plugin.wallet.api.PluginWalletService;
import online.yudream.base.plugin.wallet.api.PluginWalletTransaction;
import online.yudream.base.plugin.wallet.api.payment.PluginPaymentChannelInfo;
import online.yudream.base.plugin.wallet.api.payment.PluginPaymentCreateRequest;
import online.yudream.base.plugin.wallet.api.payment.PluginPaymentCreateResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public class AlipayAppService implements AlipayPaymentService {

    public static final String CHANNEL_CODE = "alipay";
    public static final String CHANNEL_NAME = "支付宝";
    private static final AlipayProductType SUPPORTED_PRODUCT_TYPE = AlipayProductType.PAGE;
    private static final String APP_WEB_URL_SETTING = "app.web-url";
    private static final String APP_BASE_URL_SETTING = "app.base-url";
    private static final String NOTIFY_PATH = "/api/plugins/yudream-alipay/notify";
    private static final String RETURN_PATH = "/pay/result";

    private final AlipayRepository repository;
    private final AlipayGatewayService gatewayService;
    private final PluginWalletService walletService;
    private final FrameworkServices frameworkServices;
    private final AlipayAppAssembler assembler = new AlipayAppAssembler();

    public AlipayAppService(AlipayRepository repository, AlipayGatewayService gatewayService,
                            PluginWalletService walletService, FrameworkServices frameworkServices) {
        this.repository = repository;
        this.gatewayService = gatewayService;
        this.walletService = walletService;
        this.frameworkServices = frameworkServices;
    }

    public AlipayConfig config() {
        return effectiveConfig(repository.config()).withoutSecrets();
    }

    public AlipayConfig saveConfig(AlipayConfigSaveCmd cmd) {
        AlipayConfig config = storageConfig(assembler.merge(repository.config(), cmd));
        if (config.enabled()) config.ensureUsable();
        return effectiveConfig(repository.saveConfig(config)).withoutSecrets();
    }

    public PluginPaymentChannelInfo channelInfo() {
        return new PluginPaymentChannelInfo(
                CHANNEL_CODE,
                CHANNEL_NAME,
                "i-ri:alipay-line",
                "支付宝官方收款 API",
                channelEnabled(),
                List.of(SUPPORTED_PRODUCT_TYPE.name())
        );
    }

    public boolean channelEnabled() {
        try {
            effectiveConfig(repository.config()).ensureUsable();
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public PluginPaymentCreateResult createRecharge(PluginPaymentCreateRequest request) {
        AlipayRechargeCreateDTO dto = createRecharge(new AlipayRechargeCreateCmd(
                request.userId(),
                request.assetCode(),
                request.payAmount(),
                request.walletAmount(),
                request.subject(),
                request.body(),
                request.productType()
        ), null);
        AlipayRechargeOrder order = dto.order();
        return new PluginPaymentCreateResult(
                CHANNEL_CODE,
                CHANNEL_NAME,
                order.outTradeNo(),
                order.assetCode(),
                order.amount(),
                order.walletAmount(),
                order.productType().name(),
                order.status().name(),
                payloadType(order.productType()),
                dto.payPayload(),
                order.createdAt()
        );
    }

    public AlipayRechargeCreateDTO createRecharge(AlipayRechargeCreateCmd cmd, Long currentUserId) {
        if (currentUserId != null) {
            PluginPaymentCreateResult payment = walletService.createRecharge(
                    new online.yudream.base.plugin.wallet.api.payment.PluginWalletRechargeRequest(
                            String.valueOf(currentUserId), CHANNEL_CODE, cmd.assetCode(), cmd.amount(), cmd.productType(), cmd.body()));
            return new AlipayRechargeCreateDTO(repository.findOrder(payment.outTradeNo()).orElseThrow(), payment.payPayload());
        }
        AlipayConfig config = effectiveConfig(repository.config());
        config.ensureUsable();
        String userId = ownerId(cmd.userId(), currentUserId);
        String assetCode = assetCode(cmd.assetCode());
        ensureMoneyAsset(assetCode);
        AlipayRechargeOrder order = AlipayRechargeOrder.create(
                userId,
                assetCode,
                cmd.amount(),
                cmd.walletAmount(),
                cmd.subject(),
                cmd.body(),
                productType(cmd.productType())
        ).withIdentity(config.appId(), config.sellerId());
        String payload = gatewayService.createPayPayload(config, order);
        AlipayRechargeOrder saved = repository.saveOrder(order.withOrderString(payload));
        return new AlipayRechargeCreateDTO(saved, payload);
    }

    public synchronized AlipayNotifyResultDTO handleNotify(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return new AlipayNotifyResultDTO(false, "支付宝通知参数为空", null, null);
        }
        String outTradeNo = requireText(params.get("out_trade_no"), "商户订单号不能为空");
        AlipayRechargeOrder order = repository.findOrder(outTradeNo)
                .orElseThrow(() -> new IllegalArgumentException("充值订单不存在：" + outTradeNo));
        AlipayConfig config = effectiveConfig(repository.config());
        AlipayPaymentNotification notification = verifyNotification(params,
                hasText(order.appId()) ? order.appId() : config.appId(),
                hasText(order.sellerId()) ? order.sellerId() : config.sellerId());
        String tradeNo = notification.tradeNo();
        verifyAmount(order, params.get("total_amount"));
        if (!notification.paid()) {
            return new AlipayNotifyResultDTO(true, "忽略未完成交易状态", outTradeNo, tradeNo);
        }
        if (order.status() == AlipayOrderStatus.PAID) {
            if (!tradeNo.equals(order.tradeNo())) throw new IllegalArgumentException("支付宝交易号与已入账订单不一致");
            return new AlipayNotifyResultDTO(true, "订单已入账", outTradeNo, tradeNo);
        }
        PluginWalletTransaction walletTransaction = walletService.credit(new PluginWalletChangeRequest(
                order.userId(),
                order.assetCode(),
                order.walletAmount(),
                "alipay:" + outTradeNo,
                "支付宝充值：" + outTradeNo
        ));
        repository.saveOrder(order.markPaid(tradeNo, walletTransaction.id()));
        return new AlipayNotifyResultDTO(true, "success", outTradeNo, tradeNo);
    }

    @Override
    public AlipayPaymentResult createPayment(AlipayPaymentRequest request) {
        AlipayConfig current = effectiveConfig(repository.config());
        current.ensureUsable();
        BigDecimal amount = requirePaymentAmount(request.amount());
        String outTradeNo = requireText(request.outTradeNo(), "订单号不能为空");
        if (!outTradeNo.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("订单号格式不正确");
        AlipayConfig config = new AlipayConfig(current.appId(), current.sellerId(), current.privateKey(),
                current.alipayPublicKey(), current.gatewayUrl(), callbackUrl(request.notifyUrl()),
                callbackUrl(request.returnUrl()), current.signType(), current.charset(), current.enabled());
        String form = gatewayService.createPagePayForm(config, outTradeNo, amount,
                requireText(request.subject(), "商品名称不能为空"), request.body());
        return new AlipayPaymentResult(outTradeNo, form, config.appId(), config.sellerId());
    }

    @Override
    public AlipayPaymentNotification verifyNotification(Map<String, String> params, String appId, String sellerId) {
        AlipayConfig config = effectiveConfig(repository.config());
        if (!gatewayService.verifyNotify(config, params)) throw new IllegalArgumentException("支付宝通知验签失败");
        if (!requireText(appId, "订单应用身份缺失").equals(params.get("app_id"))
                || !requireText(sellerId, "请配置支付宝收款账号 UID").equals(params.get("seller_id"))) {
            throw new IllegalArgumentException("支付宝通知应用或收款方不匹配");
        }
        return new AlipayPaymentNotification(requireText(params.get("out_trade_no"), "通知订单号缺失"),
                requireText(params.get("trade_no"), "通知交易号缺失"),
                requirePaymentAmount(new BigDecimal(requireText(params.get("total_amount"), "通知金额缺失"))),
                requireText(params.get("trade_status"), "通知交易状态缺失"));
    }

    private BigDecimal requirePaymentAmount(BigDecimal value) {
        if (value == null || value.signum() <= 0 || value.compareTo(new BigDecimal("100000000")) >= 0) {
            throw new IllegalArgumentException("支付金额超出范围");
        }
        try { return value.setScale(2, java.math.RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new IllegalArgumentException("支付金额最多两位小数"); }
    }

    private String callbackUrl(String value) {
        java.net.URI uri = java.net.URI.create(requireText(value, "支付回调地址不能为空"));
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))) {
            throw new IllegalArgumentException("支付回调地址无效");
        }
        return uri.toASCIIString();
    }

    public Optional<AlipayRechargeOrder> findOrder(String outTradeNo) {
        return repository.findOrder(outTradeNo);
    }

    public List<AlipayRechargeOrder> listOrders(int page, int size) {
        return repository.listOrders(page, size);
    }

    public long orderCount() {
        return repository.orderCount();
    }

    public List<AlipayRechargeOrder> listOrdersByUser(String userId, int page, int size) {
        return repository.listOrdersByUser(requireText(userId, "User is required"), page, size);
    }

    public long orderCountByUser(String userId) {
        return repository.orderCountByUser(requireText(userId, "User is required"));
    }

    private AlipayConfig effectiveConfig(AlipayConfig config) {
        AlipayConfig normalized = config == null ? AlipayConfig.defaults() : config.normalized();
        return new AlipayConfig(
                normalized.appId(),
                normalized.sellerId(),
                normalized.privateKey(),
                normalized.alipayPublicKey(),
                normalized.gatewayUrl(),
                effectiveCallbackUrl(normalized.notifyUrl(), NOTIFY_PATH),
                effectiveCallbackUrl(normalized.returnUrl(), RETURN_PATH),
                normalized.signType(),
                normalized.charset(),
                normalized.enabled()
        ).normalized();
    }

    private AlipayConfig storageConfig(AlipayConfig config) {
        AlipayConfig normalized = config == null ? AlipayConfig.defaults() : config.normalized();
        return new AlipayConfig(
                normalized.appId(),
                normalized.sellerId(),
                normalized.privateKey(),
                normalized.alipayPublicKey(),
                normalized.gatewayUrl(),
                storageCallbackUrl(normalized.notifyUrl(), NOTIFY_PATH),
                storageCallbackUrl(normalized.returnUrl(), RETURN_PATH),
                normalized.signType(),
                normalized.charset(),
                normalized.enabled()
        ).normalized();
    }

    private String effectiveCallbackUrl(String configuredUrl, String path) {
        String defaultUrl = defaultCallbackUrl(path);
        if (!hasText(defaultUrl)) {
            return configuredUrl;
        }
        if (!hasText(configuredUrl) || isDefaultCallbackUrl(configuredUrl, path, defaultUrl)) {
            return defaultUrl;
        }
        return configuredUrl.trim();
    }

    private String storageCallbackUrl(String configuredUrl, String path) {
        String defaultUrl = defaultCallbackUrl(path);
        if (!hasText(configuredUrl) || isDefaultCallbackUrl(configuredUrl, path, defaultUrl)) {
            return null;
        }
        return configuredUrl.trim();
    }

    private String defaultCallbackUrl(String path) {
        return publicWebUrl()
                .map(baseUrl -> baseUrl + path)
                .orElse(null);
    }

    private Optional<String> publicWebUrl() {
        return frameworkServices.setting(APP_WEB_URL_SETTING)
                .or(() -> frameworkServices.setting(APP_BASE_URL_SETTING))
                .map(this::stripTrailingSlash)
                .filter(this::hasText);
    }

    private boolean isDefaultCallbackUrl(String value, String path, String defaultUrl) {
        String text = value == null ? "" : value.trim();
        return text.equals(path) || text.equals(defaultUrl);
    }

    private String stripTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        String result = value.trim();
        while (result.endsWith("/") && result.length() > 1) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private void ensureMoneyAsset(String assetCode) {
        PluginWalletAsset asset = walletService.findAsset(assetCode)
                .orElseThrow(() -> new IllegalArgumentException("钱包资产不存在：" + assetCode));
        if (!asset.money()) {
            throw new IllegalArgumentException("支付宝充值只能入账货币类资产");
        }
        if (!asset.enabled()) {
            throw new IllegalArgumentException("钱包资产已停用：" + assetCode);
        }
    }

    private void verifyAmount(AlipayRechargeOrder order, String totalAmount) {
        if (totalAmount == null || totalAmount.isBlank()) {
            throw new IllegalArgumentException("支付宝通知金额为空");
        }
        BigDecimal notified = new BigDecimal(totalAmount).setScale(2);
        if (notified.compareTo(order.amount()) != 0) {
            throw new IllegalArgumentException("支付宝通知金额与订单金额不一致");
        }
    }

    private String ownerId(String requestUserId, Long currentUserId) {
        if (requestUserId != null && !requestUserId.isBlank()) {
            return requestUserId.trim();
        }
        if (currentUserId == null) {
            throw new IllegalArgumentException("用户不能为空");
        }
        return String.valueOf(currentUserId);
    }

    private String assetCode(String assetCode) {
        String value = trimToNull(assetCode);
        return value == null ? PluginWalletService.MONEY_ASSET_CODE : value.toUpperCase(Locale.ROOT);
    }

    private AlipayProductType productType(String productType) {
        if (productType == null || productType.isBlank()) {
            return SUPPORTED_PRODUCT_TYPE;
        }
        AlipayProductType value;
        try {
            value = AlipayProductType.valueOf(productType.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不支持的支付宝支付产品：" + productType);
        }
        if (value != SUPPORTED_PRODUCT_TYPE) {
            throw new IllegalArgumentException("支付宝充值当前仅支持电脑网页支付");
        }
        return value;
    }

    private String payloadType(AlipayProductType productType) {
        return switch (productType) {
            case FACE_TO_FACE -> "QRCODE";
            case APP -> "ORDER_STRING";
            case PAGE, WAP -> "HTML_FORM";
        };
    }

    private String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}

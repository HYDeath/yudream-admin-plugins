package online.yudream.plugin.qqbotautomation.application.service;

import java.util.Optional;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;

/** 可选 provider 每次动态解析，禁用或重载后不保留旧服务引用。 */
public final class WebsiteAdmissionService implements java.util.function.Function<PluginEvent, JoinVerificationService.Decision> {
    private final PluginContext context;

    public WebsiteAdmissionService(PluginContext context) { this.context = context; }

    @Override
    public JoinVerificationService.Decision apply(PluginEvent event) {
        if (!context.dependencyAvailable("registration-review")) return JoinVerificationService.Decision.UNDECIDED;
        try {
            var referrer = event.referrer();
            String protocol = String.valueOf(referrer.getOrDefault("protocol", "milky"));
            String appId = String.valueOf(referrer.getOrDefault("appId", ""));
            var identity = new PluginMessagingIdentity(protocol, "official".equals(protocol) ? "member_openid" : "qq",
                    event.userId(), appId, event.channelId(), event.connectionId());
            Optional<PluginUserProfile> user = context.framework().users().findByMessagingIdentity(identity)
                    .filter(candidate -> context.framework().users().listMessagingIdentities(candidate.id()).stream()
                            .anyMatch(stored -> matches(stored, identity)));
            if (user.isEmpty() || user.get().id() == null) return JoinVerificationService.Decision.UNDECIDED;
            String status = user.get().status();
            if ("DISABLED".equals(status)) return JoinVerificationService.Decision.REJECT;
            if (!"ACTIVE".equals(status)) return JoinVerificationService.Decision.UNDECIDED;
            String type = "online.yudream.base.plugin.registrationreview.api.RegistrationReviewApi";
            Object provider = service("registration-review", type);
            if (provider == null) return JoinVerificationService.Decision.UNDECIDED;
            Object result = apiType(type).getMethod("admission", String.class).invoke(provider, String.valueOf(user.get().id()));
            if (!(result instanceof Optional<?> optional) || optional.isEmpty()) return JoinVerificationService.Decision.UNDECIDED;
            Object admission = optional.get();
            if (Boolean.TRUE.equals(admission.getClass().getMethod("approved").invoke(admission))) {
                return JoinVerificationService.Decision.APPROVE;
            }
            return "rejected".equals(admission.getClass().getMethod("status").invoke(admission))
                    ? JoinVerificationService.Decision.REJECT : JoinVerificationService.Decision.UNDECIDED;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            System.getLogger("qqbot-automation").log(System.Logger.Level.WARNING, "官网准入查询不可用，保留人工审核", error);
            return JoinVerificationService.Decision.UNDECIDED;
        }
    }

    static boolean matches(PluginMessagingIdentity stored, PluginMessagingIdentity incoming) {
        if (stored == null || !java.util.Objects.equals(stored.protocol(), incoming.protocol())
                || !java.util.Objects.equals(stored.identityType(), incoming.identityType())
                || !java.util.Objects.equals(stored.identity(), incoming.identity())) return false;
        if ("milky".equals(incoming.protocol())) return "qq".equals(stored.identityType());
        return "official".equals(incoming.protocol()) && "member_openid".equals(incoming.identityType())
                && incoming.connectionId() != null && !incoming.connectionId().isBlank()
                && incoming.groupOpenid() != null && !incoming.groupOpenid().isBlank()
                && incoming.connectionId().equals(stored.connectionId()) && incoming.groupOpenid().equals(stored.groupOpenid())
                && (incoming.appId() == null || incoming.appId().isBlank() || incoming.appId().equals(stored.appId()));
    }

    private Object service(String code, String type) throws ClassNotFoundException {
        if (!context.dependencyAvailable(code)) return null;
        return context.service(code, apiType(type)).orElse(null);
    }

    private static Class<?> apiType(String type) throws ClassNotFoundException {
        return Class.forName(type, false, WebsiteAdmissionService.class.getClassLoader());
    }
}

package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.registrationreview.api.RegistrationReviewApi;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.accountrisk.api.AccountRiskApi;
import online.yudream.base.plugin.spi.core.PluginContext;

import java.util.LinkedHashMap;
import java.util.Map;

public final class ProvisionService implements online.yudream.base.plugin.registrationprovision.api.WebsitePrimaryAdmission,
        online.yudream.base.plugin.registrationprovision.api.WebsiteRoles {
    private final PluginContext context;
    private final ProvisionRepository repository;
    private final ProvisionSettings settings;
    private final java.util.function.Predicate<String> gameNameTaken;

    public ProvisionService(PluginContext context, ProvisionRepository repository, ProvisionSettings settings) {
        this(context, repository, settings,
                new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles()::nameTaken);
    }

    /** gameNameTaken 查询共享登录库是否已有同名游戏档案（测试可替换）。 */
    public ProvisionService(PluginContext context, ProvisionRepository repository, ProvisionSettings settings,
                            java.util.function.Predicate<String> gameNameTaken) {
        this.context = context;
        this.repository = repository;
        this.settings = settings;
        this.gameNameTaken = gameNameTaken;
    }

    public synchronized Map<String, Object> provision(String userId, String playerName) {
        String owner = required(userId);
        String status = authorizedReview(owner, settings.requireReviewApproved());
        var record = createSiteProfile(owner, playerName, status);
        repository.save(owner, record);
        return record;
    }

    private String authorizedReview(String owner, boolean requireApproval) {
        if (!settings.enabled()) throw new IllegalStateException("注册落地当前未启用");
        RegistrationReviewApi.Admission admission = context.service("registration-review", RegistrationReviewApi.class)
                .flatMap(api -> api.admission(owner))
                .orElseThrow(() -> new IllegalStateException("没有找到注册审核申请"));
        if (requireApproval && !admission.approved()) throw new IllegalStateException("注册审核尚未批准");
        AccountRiskApi.Decision risk = context.service("account-risk", AccountRiskApi.class)
                .map(api -> api.decision(owner)).orElse(null);
        if (settings.blockRiskReview() && risk != null && ("BLOCKED".equals(risk.status()) || "REVIEW".equals(risk.status()))) {
            throw new IllegalStateException("账号风控状态不允许自动落地：" + risk.status());
        }
        return admission.status();
    }

    private Map<String,Object> createSiteProfile(String owner, String playerName, String reviewStatus) {
        String operationId = owner;
        Map<String, Object> current = repository.find(operationId).orElseGet(LinkedHashMap::new);
        current.put("id", operationId);
        current.put("userId", owner);
        current.put("status", "PROVISIONING");
        current.put("reviewStatus", reviewStatus);
        current.put("startedAt", current.getOrDefault("startedAt", System.currentTimeMillis()));
        String profileUuid = String.valueOf(current.getOrDefault("profileUuid", ""));
        if (settings.autoCreateSkinProfile() && profileUuid.isBlank() && playerName != null && !playerName.isBlank()) {
            PluginSkinService skin = context.service("yudream-skin", PluginSkinService.class).orElse(null);
            if (skin != null) {
                String name = playerName.trim();
                // 先核对共享登录库：老玩家尚无官网皮肤角色时，不能把其角色名建到申请人名下。
                // 只在本次需要新建皮肤角色时检查；本人已有的皮肤角色（含重试）照常沿用。
                PluginSkinProfile profile = skin.findProfileByName(name).orElseGet(() -> {
                    if (gameNameTaken.test(name)) throw new IllegalStateException("游戏档案已存在，请使用老玩家关联流程");
                    return skin.createPlayerForOwner(owner, name);
                });
                if (!owner.equals(profile.ownerId())) throw new IllegalStateException("角色名已被占用");
                profileUuid = profile.uuid();
                current.put("profileUuid", profileUuid);
                current.put("profileName", profile.name());
            }
        }
        current.put("status", "PROVISIONED");
        current.put("updatedAt", System.currentTimeMillis());
        return new LinkedHashMap<>(current);
    }

    public synchronized Map<String,Object> completePrimary(String owner, String playerName, String gamePassword) {
        if (playerName == null || !playerName.matches("[A-Za-z0-9_]{3,16}")) throw new IllegalArgumentException("游戏名需要 3 到 16 位英文字母、数字或下划线");
        if (gamePassword == null || gamePassword.length() < 8 || gamePassword.length() > 128) throw new IllegalArgumentException("游戏密码需要 8 到 128 个字符");
        owner = required(owner);
        String status = authorizedReview(owner, true);
        var record = createSiteProfile(owner, playerName, status);
        if (!playerName.equals(record.get("profileName"))) throw new IllegalStateException("主号与官网角色不匹配");
        var skin = context.service("yudream-skin", PluginSkinService.class).orElseThrow();
        var profile = skin.findProfileByName(playerName).orElseThrow();
        if (!owner.equals(profile.ownerId()) || !profile.uuid().equals(record.get("profileUuid"))) throw new IllegalStateException("角色归属已变化");
        String uuid = profile.uuid().replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{32}")) throw new IllegalStateException("角色 UUID 无效");
        new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles()
                .create(owner, uuid, playerName, gamePassword, official(skin, uuid));
        record.put("gameLoginReady", true);
        repository.save(owner, record);
        return record;
    }

    @Override
    public String primaryName(String owner) {
        return repository.find(required(owner)).filter(row -> Boolean.TRUE.equals(row.get("gameLoginReady")))
                .map(row -> String.valueOf(row.get("profileName"))).orElse("");
    }

    @Override
    public synchronized void ensureAlt(String owner, String playerName, String gamePassword) {
        owner = required(owner);
        authorizedReview(owner, true);
        if (context.framework().users().findById(Long.valueOf(owner)).filter(user -> "ACTIVE".equals(user.status())).isEmpty())
            throw new IllegalStateException("当前官网账号不可用");
        if (playerName == null || !playerName.matches("[A-Za-z0-9_]{3,16}"))
            throw new IllegalArgumentException("游戏名需要 3 到 16 位英文字母、数字或下划线");
        if (playerName.equalsIgnoreCase(primaryName(owner))) throw new IllegalStateException("主号已经开通");
        var skin = context.service("yudream-skin", PluginSkinService.class).orElseThrow();
        var profile = skin.findProfileByName(playerName).orElseThrow(() -> new IllegalStateException("请先创建官网角色"));
        if (!owner.equals(profile.ownerId())) throw new IllegalStateException("请选择本人官网角色");
        String uuid = profile.uuid().replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{32}")) throw new IllegalStateException("角色 UUID 无效");
        new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles()
                .provisionAlt(owner, uuid, profile.name(), gamePassword, official(skin, uuid));
    }

    /** 正版绑定官方角色（UUID = 官方 UUID）开通时同时写入 YGLogin premiumId；旧版 yudream-skin 按非正版处理。 */
    private static boolean official(PluginSkinService skin, String uuid) {
        try {
            return skin.isOfficialProfile(uuid);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private boolean currentlyApproved(String owner) {
        return context.service("registration-review", RegistrationReviewApi.class)
                .flatMap(api -> api.admission(owner)).map(RegistrationReviewApi.Admission::approved).orElse(false);
    }

    public java.util.List<online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.GameRole> gameRoles(String owner) {
        return new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles().roles(required(owner));
    }

    public void changeGamePassword(String owner, String name, String currentPassword, String newPassword) {
        owner = required(owner);
        authorizedReview(owner, true);
        if (context.framework().users().findById(Long.valueOf(owner)).filter(user -> "ACTIVE".equals(user.status())).isEmpty())
            throw new IllegalStateException("当前官网账号不可用");
        new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles()
                .changePassword(owner, name, currentPassword, newPassword);
    }

    @Override
    public Decision decision(String playerName, String authenticatedUuid) {
        if (authenticatedUuid == null || !authenticatedUuid.matches("(?i)(?:[0-9a-f]{32}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})")) return Decision.DENIED;
        var skin = context.service("yudream-skin", PluginSkinService.class).orElseThrow();
        String uuid = authenticatedUuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
        var profile = skin.findProfileByUuid(uuid);
        if (profile.isEmpty()) return Decision.UNKNOWN;
        if (!uuid.equalsIgnoreCase(profile.get().uuid().replace("-", ""))) return Decision.DENIED;
        String owner = profile.get().ownerId();
        var record = repository.find(owner).orElse(Map.of());
        if (!Boolean.TRUE.equals(record.get("gameLoginReady"))
                || !uuid.equalsIgnoreCase(String.valueOf(record.get("profileUuid")).replace("-", ""))) return Decision.UNKNOWN;
        if (context.framework().users().findById(Long.valueOf(owner)).filter(user -> "ACTIVE".equals(user.status())).isEmpty()) return Decision.DENIED;
        var risk = context.service("account-risk", AccountRiskApi.class).map(api -> api.decision(owner));
        if (settings.blockRiskReview() && risk.filter(r -> "BLOCKED".equals(r.status()) || "REVIEW".equals(r.status())).isPresent()) return Decision.DENIED;
        return settings.enabled() && currentlyApproved(owner) ? Decision.APPROVED : Decision.DENIED;
    }

    public Map<String,Object> status(String userId) {
        String owner = required(userId);
        var stored = repository.find(owner);
        if (stored.isEmpty()) return Map.of("userId", owner, "status", "NOT_STARTED");
        var result = new LinkedHashMap<>(stored.get());
        var review = context.service("registration-review", RegistrationReviewApi.class)
                .flatMap(api -> api.admission(owner));
        result.put("reviewStatus", review.map(RegistrationReviewApi.Admission::status).orElse("pending"));
        if (Boolean.TRUE.equals(result.get("gameLoginReady"))) {
            result.put("admissionAllowed", decision(String.valueOf(result.get("profileName")),
                    String.valueOf(result.get("profileUuid"))) == Decision.APPROVED);
        }
        return result;
    }

    private static String required(String value) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException("userId 无效");
        return normalized;
    }
}

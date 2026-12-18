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
    private final java.util.function.Function<String, java.util.Optional<MojangNames.Premium>> premiumLookup;
    /** 共享登录库中同名游戏档案的持有名（测试可替换，见 {@link #withNameHolder}）。 */
    private java.util.function.Function<String, java.util.Optional<String>> nameHolder =
            name -> new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles().nameHolder(name);

    public ProvisionService(PluginContext context, ProvisionRepository repository, ProvisionSettings settings) {
        this(context, repository, settings,
                new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles()::nameTaken);
    }

    /** gameNameTaken 查询共享登录库是否已有同名游戏档案（测试可替换）。 */
    public ProvisionService(PluginContext context, ProvisionRepository repository, ProvisionSettings settings,
                            java.util.function.Predicate<String> gameNameTaken) {
        this(context, repository, settings, gameNameTaken, new MojangNames()::lookup);
    }

    /** premiumLookup 查询正版名（测试可替换）；接口不可用时抛 IllegalStateException。 */
    public ProvisionService(PluginContext context, ProvisionRepository repository, ProvisionSettings settings,
                            java.util.function.Predicate<String> gameNameTaken,
                            java.util.function.Function<String, java.util.Optional<MojangNames.Premium>> premiumLookup) {
        this.premiumLookup = premiumLookup;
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
        return completePrimary(owner, playerName, gamePassword, "");
    }

    /**
     * 游戏 ID 可用性（不区分大小写）：官网账号名、皮肤站角色、共享登录库档案与官网主号/小号映射。
     * requester 为当前登录用户（可空）：本人已占用的名称视为可用。同时给出正版状态。
     */
    /** 测试用：替换共享登录库的同名档案查询。 */
    public ProvisionService withNameHolder(java.util.function.Function<String, java.util.Optional<String>> nameHolder) {
        this.nameHolder = java.util.Objects.requireNonNull(nameHolder);
        return this;
    }

    public Map<String, Object> nameCheck(String rawName, String requester) {
        String name = rawName == null ? "" : rawName.trim();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        if (!name.matches("[A-Za-z0-9_]{3,16}")) {
            out.put("available", false);
            out.put("reason", "invalid");
            out.put("message", "游戏 ID 需要 3 到 16 位英文字母、数字或下划线");
            return out;
        }
        String me = requester == null ? "" : requester.trim();
        String taken = "";
        var users = context.framework().users();
        var siteUser = users.findByUsername(name);
        if (siteUser.isEmpty() && !name.equals(name.toLowerCase(java.util.Locale.ROOT))) siteUser = users.findByUsername(name.toLowerCase(java.util.Locale.ROOT));
        if (siteUser.isPresent() && !String.valueOf(siteUser.get().id()).equals(me)) taken = "site";
        var skin = context.service("yudream-skin", PluginSkinService.class).orElse(null);
        if (taken.isEmpty() && skin != null) {
            var profile = skin.findProfileByName(name);
            if (profile.isPresent() && !profile.get().ownerId().equals(me)) taken = "skin";
        }
        if (taken.isEmpty()) {
            var holder = nameHolder.apply(name);
            boolean mine = holder.isPresent() && !me.isEmpty() && holder.get().equals(primaryName(me));
            if (holder.isPresent() && !mine) taken = "game";
        }
        if (!taken.isEmpty()) {
            out.put("available", false);
            out.put("reason", "taken");
            out.put("message", "该游戏 ID 已被绑定");
            return out;
        }
        out.put("available", true);
        try {
            var premium = premiumLookup.apply(name);
            out.put("premium", premium.map(p -> Map.of("name", p.name(), "uuid", p.uuid())).orElse(null));
            out.put("premiumChecked", true);
        } catch (IllegalStateException error) {
            out.put("premium", null);
            out.put("premiumChecked", false);
        }
        return out;
    }

    /**
     * premiumUuid 非空 = 玩家确认「我是正版玩家」：服务端按 Mojang 复核名称与 UUID 一致后写入 YGLogin premiumId，
     * 之后进服走正版验证，启动器微软 / QQ 登录据此 UUID 找到本账号。
     * premiumUuid 为空且该名称是正版名：拒绝（非正版本人不能占用正版玩家的名字）。
     */
    public synchronized Map<String,Object> completePrimary(String owner, String playerName, String gamePassword, String premiumUuid) {
        if (playerName == null || !playerName.matches("[A-Za-z0-9_]{3,16}")) throw new IllegalArgumentException("游戏名需要 3 到 16 位英文字母、数字或下划线");
        if (gamePassword == null || gamePassword.length() < 8 || gamePassword.length() > 128) throw new IllegalArgumentException("游戏密码需要 8 到 128 个字符");
        owner = required(owner);
        String status = authorizedReview(owner, true);
        String claimed = premiumUuid == null ? "" : premiumUuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!claimed.isEmpty() && !claimed.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("正版 UUID 无效");
        var existing = repository.find(owner).orElse(Map.of());
        if (Boolean.TRUE.equals(existing.get("gameLoginLocked"))) return reopenPrimary(owner, playerName, gamePassword, claimed, existing);
        if (repository.find(owner).map(row -> !Boolean.TRUE.equals(row.get("gameLoginReady"))).orElse(true)) {
            requireLinked(owner);
            java.util.Optional<MojangNames.Premium> premium;
            try {
                premium = premiumLookup.apply(playerName);
            } catch (IllegalStateException error) {
                // 正版接口不可用：确认了正版的必须等能核对时再开通；离线开通不因外部接口故障阻塞。
                if (!claimed.isEmpty()) throw error;
                premium = java.util.Optional.empty();
            }
            if (premium.isPresent()) {
                var p = premium.get();
                if (!p.name().equals(playerName)) throw new IllegalStateException("该游戏 ID 与正版玩家「" + p.name() + "」仅大小写不同，请更换游戏 ID");
                if (claimed.isEmpty()) throw new IllegalStateException("该游戏 ID 是正版玩家名，非正版本人不能使用；如果你是该正版账号本人，请确认「我是正版玩家」");
                if (!p.uuid().equals(claimed)) throw new IllegalStateException("正版 UUID 与该游戏 ID 不符，请刷新后重试");
                if (new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles().premiumTaken(claimed)) {
                    throw new IllegalStateException("该正版账号已绑定其他游戏档案，请联系管理员");
                }
            } else if (!claimed.isEmpty()) {
                throw new IllegalStateException("该游戏 ID 不是正版玩家名，请取消「我是正版玩家」");
            }
        }
        var record = createSiteProfile(owner, playerName, status);
        if (!playerName.equals(record.get("profileName"))) throw new IllegalStateException("主号与官网角色不匹配");
        var skin = context.service("yudream-skin", PluginSkinService.class).orElseThrow();
        var profile = skin.findProfileByName(playerName).orElseThrow();
        if (!owner.equals(profile.ownerId()) || !profile.uuid().equals(record.get("profileUuid"))) throw new IllegalStateException("角色归属已变化");
        String uuid = profile.uuid().replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{32}")) throw new IllegalStateException("角色 UUID 无效");
        if (official(skin, uuid)) {
            new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles()
                    .create(owner, uuid, playerName, gamePassword, true);
        } else {
            new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles()
                    .createWithPremium(owner, uuid, playerName, gamePassword, claimed);
        }
        if (!claimed.isEmpty()) record.put("premiumUuid", claimed);
        record.put("gameLoginReady", true);
        repository.save(owner, record);
        return record;
    }

    /**
     * 停用后重新开通主号（退群后回归）：沿用原角色与进服 UUID，设置新进服密码，正版 / 皮肤库关联按停用前快照恢复。
     * 名称不能更换（停用期间一直由原档案占用）；正版身份以快照为准，不接受另报。
     */
    private Map<String, Object> reopenPrimary(String owner, String playerName, String gamePassword, String claimed,
                                              Map<String, Object> existing) {
        String name = String.valueOf(existing.get("profileName"));
        if (!name.equals(playerName)) throw new IllegalStateException("游戏登录已停用的主号只能用原游戏 ID「" + name + "」重新开通");
        String uuid = String.valueOf(existing.get("profileUuid")).replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{32}")) throw new IllegalStateException("角色 UUID 无效");
        requireBackInGroup(owner);
        var lock = repository.findLock(uuid).orElse(Map.of());
        String premium = String.valueOf(lock.getOrDefault("premiumId", ""));
        if (!claimed.isEmpty() && !claimed.equals(premium)) throw new IllegalStateException("正版身份与停用前不一致，请联系管理员");
        var skin = context.service("yudream-skin", PluginSkinService.class).orElseThrow();
        if (official(skin, uuid)) premium = uuid;
        new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles().reopen(owner, uuid, name, gamePassword, false, premium,
                String.valueOf(lock.getOrDefault("skinId", "")));
        var record = new LinkedHashMap<>(existing);
        record.put("gameLoginReady", true);
        record.remove("gameLoginLocked");
        record.remove("lockReason");
        record.remove("lockedAt");
        record.put("reopenedAt", System.currentTimeMillis());
        record.put("updatedAt", System.currentTimeMillis());
        repository.save(owner, record);
        if (!lock.isEmpty()) repository.deleteLock(uuid);
        return record;
    }

    /** 已停用游戏登录的重新开通（主号 / 小号，退群或解绑停用）：须此刻在 QQ 群内；查不到则拒绝（fail closed）。 */
    private void requireBackInGroup(String owner) {
        online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status status;
        try {
            status = membership().map(api -> api.status(owner))
                    .orElse(online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status.UNKNOWN);
        } catch (RuntimeException | LinkageError error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                    "QQ group membership check failed owner={0}: {1}", owner, error.toString());
            status = online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status.UNKNOWN;
        }
        switch (status == null ? online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status.UNKNOWN : status) {
            case IN_GROUP -> { }
            case NOT_IN_GROUP -> throw new IllegalStateException("你还未重新加入 QQ 群：请先入群，再在官网获取验证码并在群里发出，10 分钟内回来重新开通");
            default -> throw new IllegalStateException("暂时无法确认你是否已在 QQ 群内：请在官网获取验证码并在群里发出，10 分钟内回来重新开通");
        }
    }

    /** 首次开通主号：须先把本人 QQ 群身份关联到官网账号；已开通的老玩家不受影响。查不到则拒绝（fail closed）。 */
    private void requireLinked(String owner) {
        if (!settings.requireQqLink()) return;
        switch (link(owner)) {
            case LINKED -> { }
            case NOT_LINKED -> throw new IllegalStateException("开通前请先关联 QQ 群：获取验证码，在 QQ 群里发出，再回到官网点「是我」");
            default -> throw new IllegalStateException("暂时无法确认 QQ 群关联状态，请稍后重试或联系管理员");
        }
    }

    /**
     * qqrobot 已声明依赖本插件，反向再声明会成环；而未声明依赖时 service("qqrobot", …) 会被宿主直接拒绝。
     * 因此按接口类型查找，只有启用中的 qqrobot 会提供它。
     */
    private java.util.Optional<online.yudream.base.plugin.registrationprovision.api.QqGroupMembership> membership() {
        return context.services(online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.class).stream().findFirst();
    }

    private online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Link link(String owner) {
        try {
            var link = membership().map(api -> api.link(owner)).orElse(null);
            return link == null ? online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Link.UNKNOWN : link;
        } catch (RuntimeException | LinkageError error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                    "QQ group link check failed owner={0}: {1}", owner, error.toString());
            return online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Link.UNKNOWN;
        }
    }

    private boolean lockedAlt(String owner, String uuid) {
        var profiles = new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles();
        return profiles.configured() && profiles.lockedAlts(owner).stream().anyMatch(alt -> uuid.equalsIgnoreCase(alt.uuid()));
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
        var lock = repository.findLock(uuid);
        if (lock.isPresent() || lockedAlt(owner, uuid)) requireBackInGroup(owner);
        if (lock.isPresent() && gamePassword != null) {
            // 已停用小号重新开通：恢复停用前的正版 / 皮肤库关联
            String premium = official(skin, uuid) ? uuid : String.valueOf(lock.get().getOrDefault("premiumId", ""));
            new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles().reopen(owner, uuid, profile.name(), gamePassword, true, premium,
                    String.valueOf(lock.get().getOrDefault("skinId", "")));
            repository.deleteLock(uuid);
            return;
        }
        new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles()
                .provisionAlt(owner, uuid, profile.name(), gamePassword, official(skin, uuid));
    }

    @Override
    public synchronized void revokeAlt(String owner, String playerUuid) {
        lockGameLogin(owner, playerUuid, false, "alt-unbind");
    }

    @Override
    public synchronized void revokeGameLogin(String owner, String playerUuid) {
        lockGameLogin(owner, playerUuid, true, "qq-group-leave");
    }

    @Override
    public boolean gameLoginLocked(String profileUuid) {
        if (profileUuid == null) return false;
        String uuid = profileUuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{32}")) return false;
        if (repository.findLock(uuid).isPresent()) return true;
        var profile = context.service("yudream-skin", PluginSkinService.class).flatMap(skin -> skin.findProfileByUuid(uuid));
        if (profile.isEmpty()) return false;
        var record = repository.find(profile.get().ownerId()).orElse(Map.of());
        return Boolean.TRUE.equals(record.get("gameLoginLocked"))
                && uuid.equalsIgnoreCase(String.valueOf(record.get("profileUuid")).replace("-", ""));
    }

    @Override
    public java.util.List<RoleLogin> roleLogins(String owner) {
        String id = required(owner);
        var profiles = new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles();
        return profiles.configured() ? profiles.mappingsOf(id).stream().map(this::toRoleLogin).toList() : java.util.List.of();
    }

    @Override
    public java.util.Optional<RoleLogin> roleLogin(String profileUuid) {
        String uuid = profileUuid == null ? "" : profileUuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{32}")) return java.util.Optional.empty();
        var profiles = new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles();
        if (!profiles.configured()) return java.util.Optional.empty();
        var found = profiles.mappingsByUuid(uuid);
        if (found.size() > 1) throw new IllegalStateException("游戏档案同时存在主号与小号映射，请联系管理员");
        return found.stream().findFirst().map(this::toRoleLogin);
    }

    private RoleLogin toRoleLogin(online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.RoleMapping mapping) {
        var lock = repository.findLock(mapping.uuid());
        String reason = lock.map(doc -> doc.get("reason")).map(String::valueOf).orElse("");
        if (reason.isBlank() && mapping.primary() && mapping.revoked()) {
            reason = repository.find(mapping.owner()).map(doc -> doc.get("lockReason")).map(String::valueOf).orElse("");
        }
        return new RoleLogin(mapping.owner(), mapping.uuid(), mapping.name(), mapping.primary(),
                mapping.revoked() || lock.isPresent(), reason);
    }

    /** 停用前快照存入 provision_game_locks（同一事务提交前写入，写入失败则不停用）；主号另把落地记录标记为已停用。 */
    private void lockGameLogin(String owner, String playerUuid, boolean includePrimary, String reason) {
        var profiles = new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles();
        if (!profiles.configured()) return;
        String who = owner == null || owner.isBlank() ? null : owner;
        java.util.function.Consumer<online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.Snapshot> save = snapshot -> {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("id", snapshot.uuid());
            doc.put("owner", snapshot.owner());
            doc.put("table", snapshot.table());
            doc.put("name", String.valueOf(snapshot.name()));
            doc.put("premiumId", snapshot.premiumId() == null ? "" : snapshot.premiumId());
            doc.put("skinId", snapshot.skinId() == null ? "" : snapshot.skinId());
            doc.put("reason", reason);
            doc.put("lockedAt", System.currentTimeMillis());
            repository.saveLock(snapshot.uuid(), doc);
        };
        var locked = profiles.lockGameLogin(who, playerUuid, includePrimary, save);
        if (locked.result() == online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.Revoke.FOREIGN) {
            throw new IllegalStateException("该游戏档案不属于当前官网账号，请联系管理员");
        }
        var snapshot = locked.snapshot();
        if (snapshot != null && snapshot.primary() && locked.result() != online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.Revoke.NONE) {
            var record = new LinkedHashMap<>(repository.find(snapshot.owner()).orElseGet(LinkedHashMap::new));
            if (!record.isEmpty()) {
                record.put("gameLoginReady", false);
                record.put("gameLoginLocked", true);
                record.put("lockReason", reason);
                record.putIfAbsent("lockedAt", System.currentTimeMillis());
                repository.save(snapshot.owner(), record);
            }
        }
        System.getLogger("registration-provision").log(System.Logger.Level.INFO,
                "Game login lock owner={0} uuid={1} reason={2} result={3}", owner, playerUuid, reason, locked.result());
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
        // 已停用游戏登录的角色（主号或小号）一律拒绝：免密会话与准入都不能绕过停用。
        if (repository.findLock(uuid).isPresent()) return Decision.DENIED;
        String owner = profile.get().ownerId();
        var record = repository.find(owner).orElse(Map.of());
        if (Boolean.TRUE.equals(record.get("gameLoginLocked"))
                && uuid.equalsIgnoreCase(String.valueOf(record.get("profileUuid")).replace("-", ""))) return Decision.DENIED;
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
        if (stored.isEmpty()) return Map.of("userId", owner, "status", "NOT_STARTED", "requireQqLink", settings.requireQqLink());
        var result = new LinkedHashMap<>(stored.get());
        var review = context.service("registration-review", RegistrationReviewApi.class)
                .flatMap(api -> api.admission(owner));
        result.put("requireQqLink", settings.requireQqLink());
        result.put("reviewStatus", review.map(RegistrationReviewApi.Admission::status).orElse("pending"));
        if (Boolean.TRUE.equals(result.get("gameLoginLocked"))) result.put("admissionAllowed", false);
        // 已停用（解绑或退群）的小号：官网据此显示「已停用 / 重新开通」而不是「未开通」
        try {
            var profiles = new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles();
            result.put("lockedAlts", profiles.configured()
                    ? profiles.lockedAlts(owner).stream().map(online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.LockedAlt::name)
                            .filter(name -> name != null && !name.isBlank()).toList()
                    : java.util.List.of());
        } catch (RuntimeException error) {
            result.put("lockedAlts", java.util.List.of());
            result.put("lockedAltsError", true);
        }
        if (Boolean.TRUE.equals(result.get("gameLoginReady"))) {
            boolean allowed = decision(String.valueOf(result.get("profileName")),
                    String.valueOf(result.get("profileUuid"))) == Decision.APPROVED;
            result.put("admissionAllowed", allowed);
            // 进服地址只给已开通且准入的玩家
            if (allowed && !settings.serverAddress().isBlank()) {
                result.put("serverAddress", settings.serverAddress());
                result.put("serverNote", settings.serverNote());
            }
        }
        return result;
    }

    private static String required(String value) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException("userId 无效");
        return normalized;
    }
}

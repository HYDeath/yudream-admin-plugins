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
        online.yudream.base.plugin.registrationprovision.api.WebsiteRoles,
        online.yudream.base.plugin.registrationprovision.api.WebsiteAccounts {
    private final PluginContext context;
    private final ProvisionRepository repository;
    private final ProvisionSettings settings;
    private final java.util.function.Predicate<String> gameNameTaken;
    private final java.util.function.Function<String, java.util.Optional<MojangNames.Premium>> premiumLookup;
    /** 共享登录库中同名游戏档案的持有名（测试可替换，见 {@link #withNameHolder}）。 */
    private java.util.function.Function<String, java.util.Optional<String>> nameHolder =
            name -> new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles().nameHolder(name);
    /** 共享登录库访问（测试可替换，见 {@link #withGameProfiles}）。 */
    private java.util.function.Supplier<online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles> gameProfiles;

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
        this.gameProfiles = () -> new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles(repository::slotFreed);
    }

    /** 测试用：替换共享登录库。 */
    ProvisionService withGameProfiles(java.util.function.Supplier<online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles> gameProfiles) {
        this.gameProfiles = java.util.Objects.requireNonNull(gameProfiles);
        return this;
    }

    private online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles profiles() {
        return gameProfiles.get();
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
     * 之后进服走正版验证；同时登记正版身份关联，启动器微软登录据此 UUID 找到本账号。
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
        boolean premiumVerified = false;
        if (repository.find(owner).map(row -> !Boolean.TRUE.equals(row.get("gameLoginReady"))).orElse(true)) {
            requireLinked(owner);
            requireGameIdSlot(owner, "", playerName); // 先核对再建角色，被拒时不留下多余角色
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
                if (profiles().premiumTaken(claimed)) {
                    throw new IllegalStateException("该正版账号已绑定其他游戏档案，请联系管理员");
                }
                requirePremiumFree(owner, claimed);
                premiumVerified = true;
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
        boolean isOfficial = official(skin, uuid);
        synchronized (gameIdLock(owner)) {
            requireGameIdSlot(owner, uuid, playerName);
            if (isOfficial) profiles().create(owner, uuid, playerName, gamePassword, true);
            else profiles().createWithPremium(owner, uuid, playerName, gamePassword, claimed);
        }
        // 已开通的主号重复提交时不会再核对正版，提交的 UUID 不可信，不能据此登记
        // 微软验证绑定的官方角色以角色自身 UUID 为准，与写进登录库的一致
        String premiumId = isOfficial ? uuid : claimed;
        if (premiumVerified) record.put("premiumUuid", premiumId);
        record.put("gameLoginReady", true);
        repository.save(owner, record);
        if (premiumVerified) registerPremium(owner, uuid, playerName, premiumId);
        return record;
    }

    /**
     * 停用后重新开通主号（退群后回归）：沿用原角色与进服 UUID，设置新进服密码，正版 / 皮肤库关联按停用前快照恢复。
     * 名称不能更换（停用期间一直由原档案占用）；正版身份以快照为准，不接受另报。
     */
    private Map<String, Object> reopenPrimary(String owner, String playerName, String gamePassword, String claimed,
                                              Map<String, Object> existing) {
        String recorded = String.valueOf(existing.get("profileName"));
        String uuid = String.valueOf(existing.get("profileUuid")).replace("-", "").toLowerCase(java.util.Locale.ROOT);
        var lock = repository.findLock(uuid).orElse(Map.of());
        String name = lockedName(lock, recorded);
        if (!name.equals(playerName) && !recorded.equals(playerName))
            throw new IllegalStateException("游戏登录已停用的主号只能用原游戏 ID「" + name + "」重新开通");
        if (!uuid.matches("[0-9a-f]{32}")) throw new IllegalStateException("角色 UUID 无效");
        requireBackInGroup(owner);
        String premium = String.valueOf(lock.getOrDefault("premiumId", ""));
        if (!claimed.isEmpty() && !claimed.equals(premium)) throw new IllegalStateException("正版身份与停用前不一致，请联系管理员");
        var skin = context.service("yudream-skin", PluginSkinService.class).orElseThrow();
        if (official(skin, uuid)) premium = uuid;
        profiles().reopen(owner, uuid, name, gamePassword, false, premium,
                String.valueOf(lock.getOrDefault("skinId", "")));
        var record = new LinkedHashMap<>(existing);
        record.put("gameLoginReady", true);
        record.put("profileName", name);
        record.remove("gameLoginLocked");
        record.remove("lockReason");
        record.remove("lockedAt");
        record.put("reopenedAt", System.currentTimeMillis());
        record.put("updatedAt", System.currentTimeMillis());
        repository.save(owner, record);
        if (!lock.isEmpty()) repository.deleteLock(uuid);
        registerPremium(owner, uuid, name, premium);
        recheckRename(owner);
        return record;
    }

    /**
     * 停用时登录库里的角色名。正版改名后还没同步完就被停用的角色，开通记录和皮肤站仍是旧名，而旧名可能已归别人，
     * 所以重新开通以停用快照为准；没有快照或快照里没有名字时用 fallback。
     */
    private static String lockedName(Map<String, Object> lock, String fallback) {
        return lock.get("name") instanceof String name && name.matches("[A-Za-z0-9_]{3,16}") ? name : fallback;
    }

    /** 重新开通后马上核对一次改名，皮肤站等处不用等下一轮巡检。 */
    private void recheckRename(String owner) {
        if (renames != null) renames.recheck(owner);
    }

    /** 正版身份已属于其他官网账号时拒绝开通，避免登录库和身份关联各归一人；身份服务查不到时照常开通。 */
    private void requirePremiumFree(String owner, String premium) {
        java.util.Optional<String> holder;
        try {
            holder = OfficialIdentityLinks.owner(context, premium);
        } catch (RuntimeException | LinkageError error) {
            warnPremium("正版身份关联暂时无法核对", owner, premium, error);
            return;
        }
        if (holder.filter(value -> !value.equals(owner)).isPresent()) {
            throw new IllegalStateException("该正版账号已关联其他官网账号，请联系管理员");
        }
    }

    /**
     * 游戏登录写好之后登记正版身份：身份关联（启动器认出正版玩家）和皮肤站的正版 UUID（默认使用正版皮肤）。
     * 玩家已经选了皮肤库皮肤的不登记到皮肤站：登记后会默认换成正版皮肤，等于改掉玩家的选择。
     * premium 必须已由 Mojang 核对，或来自停用前快照；为空时不处理。两处都可重复执行，失败只记日志，不影响已经开通的游戏登录。
     */
    private void registerPremium(String owner, String profileUuid, String name, String premium) {
        String official = premium == null ? "" : premium.replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!official.matches("[0-9a-f]{32}")) return;
        try {
            OfficialIdentityLinks.link(context, owner, official, name);
        } catch (RuntimeException | LinkageError error) {
            warnPremium("正版身份关联未登记，启动器会显示尚未开通", owner, official, error);
        }
        if (official.equals(profileUuid)) return; // 微软验证绑定的官方角色，皮肤站本来就按正版处理
        try {
            var skin = context.service("yudream-skin", PluginSkinService.class).orElseThrow();
            if (skin.premiumUuid(profileUuid).isPresent()) return;
            if (skin.findProfileByUuid(profileUuid).filter(role -> role.skin() != null).isPresent()) return;
            skin.linkPremiumUuid(profileUuid, official);
        } catch (RuntimeException | LinkageError error) {
            warnPremium("皮肤站未登记正版 UUID", owner, official, error);
        }
    }

    private static void warnPremium(String what, String owner, String official, Throwable error) {
        System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                "{0} owner={1} premium={2}: {3}", what, owner, official, error.toString());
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
            case NOT_LINKED -> throw new IllegalStateException("开通前请先加入并关联 QQ 群：获取 6 位验证码填进入群申请；已在群里的，在群里发出后回到官网点「是我」");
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

    /** 本人已停用小号里登录名是 name 的那个；改名没同步完时皮肤站还是旧名，按皮肤站名字会找不到或找错。 */
    private java.util.Optional<String> lockedAltNamed(String owner, String name) {
        var profiles = profiles();
        if (!profiles.configured()) return java.util.Optional.empty();
        return profiles.lockedAlts(owner).stream().filter(alt -> name.equalsIgnoreCase(alt.name()))
                .map(online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.LockedAlt::uuid).findFirst();
    }

    private boolean lockedAlt(String owner, String uuid) {
        var profiles = profiles();
        return profiles.configured() && profiles.lockedAlts(owner).stream().anyMatch(alt -> uuid.equalsIgnoreCase(alt.uuid()));
    }

    @Override
    public String primaryName(String owner) {
        return repository.find(required(owner)).filter(row -> Boolean.TRUE.equals(row.get("gameLoginReady")))
                .map(row -> String.valueOf(row.get("profileName"))).orElse("");
    }

    @Override
    public long joinedAt(String owner) {
        // 退群锁号期间也要能查到，所以只看有没有开通过
        return repository.find(required(owner)).filter(row -> "PROVISIONED".equals(row.get("status")))
                .map(row -> number(row.get("startedAt"))).orElse(0L);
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
        var profile = lockedAltNamed(owner, playerName).flatMap(skin::findProfileByUuid).or(() -> skin.findProfileByName(playerName))
                .orElseThrow(() -> new IllegalStateException("请先创建官网角色"));
        if (!owner.equals(profile.ownerId())) throw new IllegalStateException("请选择本人官网角色");
        String uuid = profile.uuid().replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{32}")) throw new IllegalStateException("角色 UUID 无效");
        var lock = repository.findLock(uuid);
        if (lock.isPresent() || lockedAlt(owner, uuid)) requireBackInGroup(owner);
        synchronized (gameIdLock(owner)) {
        String name = lockedName(lock.orElse(Map.of()), profile.name());
        // 群里绑定角色时按皮肤站名字来：改名后皮肤站可能还是旧名，本人已开通的角色（含主号）不用再建一次
        if (gamePassword == null && lock.isEmpty() && profiles().configured() && profiles().roles(owner).stream()
                .anyMatch(role -> uuid.equalsIgnoreCase(role.uuid().replace("-", "")) && !name.equalsIgnoreCase(role.name()))) return;
        requireGameIdSlot(owner, uuid, name);
        if (lock.isPresent() && gamePassword != null) {
            // 已停用小号重新开通：恢复停用前的正版 / 皮肤库关联
            String premium = official(skin, uuid) ? uuid : String.valueOf(lock.get().getOrDefault("premiumId", ""));
            profiles().reopen(owner, uuid, name, gamePassword, true, premium,
                    String.valueOf(lock.get().getOrDefault("skinId", "")));
            repository.deleteLock(uuid);
            registerPremium(owner, uuid, name, premium);
            recheckRename(owner);
            return;
        }
        profiles()
                .provisionAlt(owner, uuid, profile.name(), gamePassword, official(skin, uuid));
        }
    }

    /** 与 qqrobot 绑定共用的进程内锁（两个插件类加载器不同，用驻留字符串）；数据库侧另有事务内核对。 */
    private static Object gameIdLock(String owner) {
        return ("yg-game-ids:" + owner).intern();
    }

    /**
     * 主号、小号与 QQ 侧绑定记录合并去重后最多 {@value #MAX_GAME_IDS} 个。已占用名额的角色重新开通不受影响；
     * 已超额的老账号不处理，只是不能再新增。
     */
    private void requireGameIdSlot(String owner, String uuid, String name) {
        java.util.Map<String, String> used = new java.util.HashMap<>();
        for (var role : occupyingRoles(owner)) used.put(role.uuid().replace("-", "").toLowerCase(java.util.Locale.ROOT), role.name());
        if (used.containsKey(uuid) || used.values().stream().anyMatch(name::equalsIgnoreCase)) return;
        java.util.Map<String, String> bound;
        try {
            bound = membership().map(api -> api.boundRoles(owner)).orElse(java.util.Map.of());
        } catch (RuntimeException | LinkageError error) {
            throw new IllegalStateException("暂时无法核对游戏 ID 数量，请稍后重试", error);
        }
        bound.forEach((id, player) -> {
            if (!player.equalsIgnoreCase(name) && used.values().stream().noneMatch(player::equalsIgnoreCase))
                used.put(id.replace("-", ""), player);
        });
        used.remove(uuid);
        if (used.size() >= MAX_GAME_IDS)
            throw new IllegalStateException(online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.LIMIT_REACHED);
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
        var profiles = profiles();
        return profiles.configured() ? profiles.mappingsOf(id).stream().map(this::toRoleLogin).toList() : java.util.List.of();
    }

    @Override
    public java.util.List<RoleLogin> occupyingRoles(String owner) {
        String id = required(owner);
        var profiles = profiles();
        return profiles.configured() ? profiles.occupying(id).stream().map(this::toRoleLogin).toList() : java.util.List.of();
    }

    /** 超过两个游戏 ID 的老账号：只报告，不停用、不删除。 */
    public java.util.List<Map<String, Object>> overLimit() {
        return profiles().overLimit().entrySet().stream().map(row -> Map.<String, Object>of("userId", row.getKey(),
                "count", row.getValue().size(), "roles", row.getValue().stream().map(role -> Map.of("name", role.name(),
                        "primary", role.primary(), "locked", role.revoked())).toList())).toList();
    }

    @Override
    public java.util.Optional<RoleLogin> roleLogin(String profileUuid) {
        String uuid = profileUuid == null ? "" : profileUuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{32}")) return java.util.Optional.empty();
        var profiles = profiles();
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
        var profiles = profiles();
        if (!profiles.configured()) return;
        String who = owner == null || owner.isBlank() ? null : owner;
        java.util.function.Consumer<online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.Snapshot> save = snapshot -> {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("id", snapshot.uuid());
            doc.put("owner", snapshot.owner());
            doc.put("table", snapshot.table());
            doc.put("name", snapshot.name() == null ? "" : snapshot.name());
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
        String id = required(owner);
        var roles = profiles().roles(id);
        if (renames == null || roles.stream().noneMatch(online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.GameRole::premium)) return roles;
        renames.touch(id);
        return roles.stream().map(role -> role.premium() ? role.withNotice(renames.noticeFor(role.uuid(), role.name()).orElse(null)) : role).toList();
    }

    /** 正版改名同步；未装配时角色列表照常，只是没有改名提示。 */
    private volatile PremiumRenames renames;

    public void attachRenames(PremiumRenames renames) {
        this.renames = renames;
    }

    public java.util.List<Map<String, Object>> renameNotices() {
        return repository.renameNotices();
    }

    /** 正版改名后主号的开通记录跟上新名。在锁内重新读取再改这一项，不影响同时发生的停用、重新开通。 */
    public synchronized void followPrimaryName(String owner, String profileUuid, String name) {
        repository.find(owner)
                .filter(row -> profileUuid.equals(String.valueOf(row.get("profileUuid")).replace("-", "").toLowerCase(java.util.Locale.ROOT)))
                .filter(row -> !name.equals(row.get("profileName")))
                .ifPresent(row -> {
                    var record = new LinkedHashMap<>(row);
                    record.put("profileName", name);
                    record.put("updatedAt", System.currentTimeMillis());
                    repository.save(owner, record);
                });
    }

    /** 注册时误点「我是正版玩家」的本人角色转回离线；confirmName 须与角色名完全一致（二次确认）。 */
    public synchronized Map<String, Object> revertPremium(String owner, String name, String confirmName) {
        String id = required(owner);
        if (name == null || name.isBlank() || !name.equals(confirmName)) throw new IllegalArgumentException("请输入完整的游戏 ID 确认（区分大小写）");
        authorizedReview(id, true);
        if (context.framework().users().findById(Long.valueOf(id)).filter(user -> "ACTIVE".equals(user.status())).isEmpty())
            throw new IllegalStateException("当前官网账号不可用");
        var skin = context.service("yudream-skin", PluginSkinService.class).orElseThrow(() -> new IllegalStateException("皮肤服务暂不可用，请稍后重试"));
        String[] premium = new String[1];
        String uuid = profiles().revertPremium(id, name, official -> {
            if (skin.officialBindOwner(official).isPresent()) throw new IllegalStateException("这个正版账号已通过微软验证绑定，不能转回离线");
            premium[0] = official;
        });
        repository.find(id).filter(row -> row.get("premiumUuid") != null)
                .filter(row -> uuid.equals(String.valueOf(row.get("profileUuid")).replace("-", "").toLowerCase(java.util.Locale.ROOT)))
                .ifPresent(row -> {
                    var record = new LinkedHashMap<>(row);
                    record.remove("premiumUuid");
                    record.put("premiumRevertedFrom", premium[0]);
                    record.put("premiumRevertedAt", System.currentTimeMillis());
                    record.put("updatedAt", System.currentTimeMillis());
                    repository.save(id, record);
                });
        try {
            OfficialIdentityLinks.release(context, id, premium[0]);
        } catch (RuntimeException | LinkageError error) {
            warnPremium("正版身份关联未释放，启动器仍会显示已开通", id, premium[0], error);
        }
        // 皮肤站只影响外观，失败不回滚进服状态
        try { if (skin.premiumUuid(uuid).filter(premium[0]::equals).isPresent()) skin.linkPremiumUuid(uuid, null); }
        catch (RuntimeException | LinkageError error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING, "premium skin unlink failed uuid={0}: {1}", uuid, error.toString());
        }
        System.getLogger("registration-provision").log(System.Logger.Level.INFO,
                "Premium reverted to offline owner={0} name={1} uuid={2} premium={3}", id, name, uuid, premium[0]);
        return Map.of("name", name, "uuid", uuid, "premium", false);
    }

    public void changeGamePassword(String owner, String name, String currentPassword, String newPassword) {
        owner = required(owner);
        authorizedReview(owner, true);
        if (context.framework().users().findById(Long.valueOf(owner)).filter(user -> "ACTIVE".equals(user.status())).isEmpty())
            throw new IllegalStateException("当前官网账号不可用");
        profiles()
                .changePassword(owner, name, currentPassword, newPassword);
    }

    @Override
    public Account account(String owner) {
        String id = required(owner);
        var user = context.framework().users().findById(Long.valueOf(id));
        var admission = context.service("registration-review", RegistrationReviewApi.class)
                .orElseThrow(() -> new IllegalStateException("注册审核服务暂不可用")).admission(id);
        long since = number(repository.find(id).orElse(Map.of()).get("startedAt"));
        if (since == 0) since = admission.map(RegistrationReviewApi.Admission::updatedAt).orElse(0L);
        Standing standing;
        if (user.filter(row -> "ACTIVE".equals(row.status())).isEmpty()) standing = Standing.DISABLED;
        else if (admission.filter(RegistrationReviewApi.Admission::approved).isEmpty()) standing = Standing.NOT_APPROVED;
        else standing = settings.blockRiskReview() && restricted(id) ? Standing.RESTRICTED : Standing.APPROVED;
        return new Account(id, standing, since);
    }

    private boolean restricted(String owner) {
        if (!context.dependencyAvailable("account-risk")) return false;
        var risk = context.service("account-risk", AccountRiskApi.class)
                .orElseThrow(() -> new IllegalStateException("账号风控服务暂不可用")).decision(owner);
        return risk != null && ("BLOCKED".equals(risk.status()) || "REVIEW".equals(risk.status()));
    }

    private static long number(Object value) {
        if (value instanceof Number number) return number.longValue();
        try {
            return value == null ? 0 : Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException error) {
            return 0;
        }
    }

    @Override
    public java.util.Optional<String> ownerOf(String profileUuid) {
        String uuid = profileUuid == null ? "" : profileUuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{32}")) return java.util.Optional.empty();
        return context.service("yudream-skin", PluginSkinService.class)
                .orElseThrow(() -> new IllegalStateException("官网角色服务暂不可用")).findProfileByUuid(uuid)
                .map(PluginSkinProfile::ownerId).filter(owner -> owner != null && owner.matches("[1-9][0-9]{0,18}"))
                .or(() -> roleLogin(uuid).map(RoleLogin::owner));
    }

    /** 官网据此决定要不要提示玩家先入群；读取失败时按不需要显示，进服检查另行判断。 */
    private boolean groupEntryRequired() {
        try {
            return membership().map(api -> api.entryRequired()).orElse(false);
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }

    static final String GROUP_CHECK_FAILED = "暂时无法确认你的账号与 QQ 群状态，请稍后重试。";

    /** 开启「须在 QQ 群内」后对主号与小号同样生效；查不到时按暂时不可用拒绝，不说成「不在群内」。 */
    @Override
    public java.util.Optional<String> entryRefusal(String authenticatedUuid) {
        try {
            var group = membership().orElse(null);
            if (group == null || !group.entryRequired()) return java.util.Optional.empty();
            var owner = ownerOf(authenticatedUuid);
            return group.entryRefusal(owner.isEmpty() ? null : account(owner.get()));
        } catch (RuntimeException | LinkageError error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                    "QQ group entry check failed uuid={0}: {1}", authenticatedUuid, error.toString());
            return java.util.Optional.of(GROUP_CHECK_FAILED);
        }
    }

    @Override
    public Decision decision(String playerName, String authenticatedUuid) {
        Decision decision = reviewDecision(authenticatedUuid);
        return decision != Decision.DENIED && entryRefusal(authenticatedUuid).isPresent() ? Decision.DENIED : decision;
    }

    private Decision reviewDecision(String authenticatedUuid) {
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
        if (stored.isEmpty()) return Map.of("userId", owner, "status", "NOT_STARTED", "requireQqLink", settings.requireQqLink(),
                "groupEntryRequired", groupEntryRequired());
        var result = new LinkedHashMap<>(stored.get());
        var review = context.service("registration-review", RegistrationReviewApi.class)
                .flatMap(api -> api.admission(owner));
        result.put("requireQqLink", settings.requireQqLink());
        result.put("groupEntryRequired", groupEntryRequired());
        result.put("reviewStatus", review.map(RegistrationReviewApi.Admission::status).orElse("pending"));
        if (Boolean.TRUE.equals(result.get("gameLoginLocked"))) result.put("admissionAllowed", false);
        // 已停用（解绑或退群）的小号：官网据此显示「已停用 / 重新开通」而不是「未开通」
        try {
            var profiles = profiles();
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
            if (!allowed) entryRefusal(String.valueOf(result.get("profileUuid"))).ifPresent(reason -> result.put("entryMessage", reason));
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

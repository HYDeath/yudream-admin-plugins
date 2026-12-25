package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.plugin.qqrobot.domain.BindingRecord;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Uses only verified messaging identities and profiles owned by the same site account. */
public final class WebsiteGameBinding {
    private static final String SKIN = "yudream-skin";

    private final PluginContext context;
    private final RegistrationReviewIntegration review;
    private final BindingService bindings;

    public WebsiteGameBinding(PluginContext context, RegistrationReviewIntegration review, BindingService bindings) {
        this.context = context;
        this.review = review;
        this.bindings = bindings;
    }

    private online.yudream.base.plugin.spi.system.user.PluginUserService users;

    /** 换成 {@link LinkedUsers} 包装后的用户服务；不设置时直接用宿主的。 */
    public void attachUsers(online.yudream.base.plugin.spi.system.user.PluginUserService users) {
        this.users = users;
    }

    private online.yudream.base.plugin.spi.system.user.PluginUserService users() {
        return users != null ? users : context.framework().users();
    }

    public Optional<BindingRecord> initialBinding(String player, String uuid, String serverId) {
        return skin().flatMap(skin -> skin.findProfileByName(player)
                .filter(profile -> uuid.equals(BindingService.canonicalUuid(profile.uuid())))
                .flatMap(profile -> {
                    Long owner = ownerId(profile.ownerId());
                    if (owner == null || skin.findProfilesByOwner(profile.ownerId()).size() != 1) {
                        return Optional.empty();
                    }
                    var identities = users().listMessagingIdentities(owner).stream()
                            .filter(WebsiteGameBinding::usable)
                            .filter(identity -> confirmedOwner(identity, owner))
                            .distinct()
                            .toList();
                    if (identities.size() != 1 || !reviewAllows(identities.getFirst())) return Optional.empty();
                    return bindings.linkInitialProfile(identities.getFirst(), profile.name(), uuid, serverId);
                }));
    }

    /** Empty indicates a legacy player or an unprovisioned extra role. */
    public Optional<Boolean> primaryAdmission(String player, String uuid) {
        if (!context.dependencyAvailable("registration-provision")) return Optional.empty();
        var api = context.service("registration-provision",
                online.yudream.base.plugin.registrationprovision.api.WebsitePrimaryAdmission.class);
        if (api.isEmpty()) throw QqRobotException.unavailable("官网主号审核暂不可用");
        return switch (api.get().decision(player, uuid)) {
            case UNKNOWN -> Optional.empty();
            case APPROVED -> Optional.of(true);
            case DENIED -> Optional.of(false);
        };
    }

    /** 因「须在 QQ 群内」不能进服的原因；查不到时抛异常（按暂不可用处理）。只在开启该要求时调用。 */
    public Optional<String> entryRefusal(String uuid) {
        if (!context.dependencyAvailable("registration-provision")) throw QqRobotException.unavailable("官网账号服务暂不可用");
        return context.service("registration-provision", online.yudream.base.plugin.registrationprovision.api.WebsitePrimaryAdmission.class)
                .orElseThrow(() -> QqRobotException.unavailable("官网账号服务暂不可用")).entryRefusal(uuid);
    }

    /** 占用名额的官网角色（UUID → 角色名）；未安装 registration-provision 时为空。 */
    public java.util.Map<String, String> occupyingRoles(Long owner) {
        if (!context.dependencyAvailable("registration-provision")) return java.util.Map.of();
        try {
            var result = new java.util.LinkedHashMap<String, String>();
            for (var role : roles().occupyingRoles(owner.toString())) result.put(role.uuid(), role.name());
            return result;
        } catch (IllegalStateException | LinkageError error) {
            throw QqRobotException.unavailable("暂时无法核对游戏 ID 数量，请稍后重试");
        }
    }

    public BindingService.BindOutcome addProfile(PluginMessagingIdentity identity, String playerName) {
        if (!usable(identity)) throw QqRobotException.badRequest("请先在官网验证当前 QQ 身份");
        Long owner = users().findByMessagingIdentity(identity).map(profile -> profile.id())
                .orElseThrow(() -> QqRobotException.conflict("请先在官网验证当前 QQ 身份"));
        boolean registered = users().listMessagingIdentities(owner).stream()
                .anyMatch(value -> sameMessagingIdentity(value, identity));
        if (!registered) throw QqRobotException.conflict("请先在官网验证当前 QQ 身份");
        if (!reviewAllows(identity)) throw QqRobotException.conflict("请先完成官网注册审核");
        List<PluginSkinProfile> profiles = skin()
                .orElseThrow(() -> QqRobotException.unavailable("官网游戏角色服务暂不可用"))
                .findProfilesByOwner(owner.toString());
        PluginSkinProfile profile = profiles.stream().filter(row -> owner.toString().equals(row.ownerId())
                && row.name().equalsIgnoreCase(playerName)).findFirst()
                .orElseThrow(() -> QqRobotException.notFound("官网账号下没有这个游戏角色，请先在官网验证或创建角色"));
        String uuid = BindingService.canonicalUuid(profile.uuid());
        if (uuid.isBlank()) throw QqRobotException.conflict("角色缺少有效 UUID，请联系管理员");
        if (!profile.name().equalsIgnoreCase(primaryName(owner))) {
            try {
                roles().ensureAlt(owner.toString(), profile.name(), null);
            } catch (IllegalArgumentException | IllegalStateException error) {
                throw QqRobotException.conflict(error.getMessage());
            }
        }
        return bindings.bindWithResult(identity.identity(), "", profile.name(), "", identity.groupOpenid(),
                identity.connectionId(), identity.protocol(), uuid);
    }

    /** 站点用户名下全部游戏角色名：yudream-skin 归属档案 + 本插件绑定记录（主号与小号）。 */
    public List<String> siteRoles(Long owner) {
        List<String> names = new java.util.ArrayList<>();
        skin().ifPresent(skin -> skin.findProfilesByOwner(owner.toString()).stream()
                .filter(row -> owner.toString().equals(row.ownerId()))
                .map(PluginSkinProfile::name).forEach(names::add));
        try {
            bindings.siteRecords(owner).stream().map(BindingRecord::playerName).forEach(names::add);
        } catch (RuntimeException ignored) {
            // 绑定查询失败时仍按官网档案踢出。
        }
        return names;
    }

    private online.yudream.base.plugin.registrationprovision.api.WebsiteRoles roles() {
        return context.service("registration-provision", online.yudream.base.plugin.registrationprovision.api.WebsiteRoles.class)
                .orElseThrow(() -> QqRobotException.unavailable("官网角色建档服务暂不可用"));
    }

    /** 停用小号游戏登录；未安装 registration-provision 时没有可停用的游戏档案。 */
    public void revokeAlt(Long owner, String playerUuid) {
        if (!context.dependencyAvailable("registration-provision")) return;
        try {
            roles().revokeAlt(owner == null ? null : owner.toString(), playerUuid);
        } catch (IllegalArgumentException | IllegalStateException error) {
            String message = error.getMessage();
            throw QqRobotException.conflict(message == null || message.isBlank() ? "小号游戏登录停用失败，请稍后重试" : message);
        }
    }

    /** 停用主号或小号的游戏登录（退群）；未安装 registration-provision 时无操作。 */
    public void revokeGameLogin(Long owner, String playerUuid) {
        if (!context.dependencyAvailable("registration-provision")) return;
        try {
            roles().revokeGameLogin(owner == null ? null : owner.toString(), playerUuid);
        } catch (IllegalArgumentException | IllegalStateException error) {
            String message = error.getMessage();
            throw QqRobotException.conflict(message == null || message.isBlank() ? "游戏登录停用失败，请稍后重试" : message);
        }
    }

    /** 退群停用结果：locked 本次停用，failed 停用失败（角色名）；failedUuids 供绑定清理跳过对应记录。 */
    public record LeaveLock(List<String> locked, List<String> failed, java.util.Set<String> failedUuids) {}

    /**
     * 退群：以官网账号为准，停用其名下主号与全部小号（不依赖绑定记录）。单个失败不影响其余角色；
     * 已停用的再执行一次无副作用。角色列表读取失败时抛异常，此时一个都不停用。
     */
    public LeaveLock lockAllRoles(Long owner) {
        List<String> locked = new java.util.ArrayList<>();
        List<String> failed = new java.util.ArrayList<>();
        java.util.Set<String> failedUuids = new java.util.HashSet<>();
        if (context.dependencyAvailable("registration-provision")) {
            for (var role : roles().roleLogins(owner.toString())) {
                try {
                    revokeGameLogin(owner, role.uuid());
                    if (!role.locked()) locked.add(role.name());
                } catch (RuntimeException error) {
                    failed.add(role.name());
                    failedUuids.add(BindingService.canonicalUuid(role.uuid()));
                    System.getLogger(WebsiteGameBinding.class.getName()).log(System.Logger.Level.WARNING,
                            "Group leave lock failed: owner={0} player={1} reason={2}", owner, role.name(), error.getMessage());
                }
            }
        }
        return new LeaveLock(List.copyOf(locked), List.copyOf(failed), java.util.Set.copyOf(failedUuids));
    }

    /** 官网账号名下现在能进服的游戏角色（UUID → 角色名，主号在前）；读取失败时抛异常。 */
    public java.util.Map<String, String> playableRoles(Long owner) {
        if (!context.dependencyAvailable("registration-provision")) return java.util.Map.of();
        try {
            var result = new java.util.LinkedHashMap<String, String>();
            for (var role : roles().roleLogins(owner.toString()))
                if (!role.locked()) result.put(BindingService.canonicalUuid(role.uuid()), role.name());
            return result;
        } catch (IllegalStateException | LinkageError error) {
            throw QqRobotException.unavailable("暂时查不到你的游戏角色，请稍后再试");
        }
    }

    /** 该名字是不是官网登记的游戏角色；查不到时按不是处理，只用于显示。 */
    public boolean registeredRole(String player) {
        try {
            return skin().flatMap(skin -> skin.findProfileByName(player)).isPresent();
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }

    /** 该玩家在游戏里实际显示的皮肤（出图用）。 */
    public Optional<AvatarService.Skin> gameSkin(String player) {
        return skin().flatMap(skin -> skin.findGameSkin(player).flatMap(texture -> skin.readTexture(texture.hash()).map(file -> {
            try (var stream = file.inputStream()) {
                return new AvatarService.Skin(stream.readAllBytes(), "slim".equalsIgnoreCase(texture.model()));
            } catch (java.io.IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        })));
    }

    /** 若此刻停用会涉及的角色名（主号在前）；只读。 */
    public List<String> activeRoles(Long owner) {
        if (!context.dependencyAvailable("registration-provision")) return List.of();
        return roles().roleLogins(owner.toString()).stream().filter(role -> !role.locked()).map(role -> role.name()).toList();
    }

    /** 游戏登录已停用的官网角色，进服被拒时给玩家看的说明；未停用或查不到时为空，由调用方给出审核提示。 */
    public Optional<String> lockedMessage(String playerUuid) {
        try {
            if (!context.dependencyAvailable("registration-provision")) return Optional.empty();
            return roles().roleLogin(playerUuid).filter(role -> role.locked()).map(role -> {
                String who = (role.primary() ? "主号" : "小号") + "「" + role.name() + "」";
                return switch (role.lockReason()) {
                    case "qq-group-leave" -> "你已退出 QQ 群，" + who + "的游戏登录已停用，游戏 ID 仍为你保留。\n请先重新加入 QQ 群，再到官网重新开通。";
                    case "alt-unbind" -> who + "已解绑，游戏登录已停用，游戏 ID 仍为你保留。\n如需继续使用，请到官网重新开通。";
                    default -> who + "的游戏登录已停用，游戏 ID 仍为你保留。\n请到官网查看并重新开通。";
                };
            });
        } catch (RuntimeException | LinkageError error) {
            return Optional.empty();
        }
    }

    /** 该 UUID 是否为某个官网账号的角色；读取失败时抛异常。 */
    public boolean websiteRole(String playerUuid) {
        return context.dependencyAvailable("registration-provision") && roles().roleLogin(playerUuid).isPresent();
    }

    public String primaryName(Long owner) {
        return roles().primaryName(owner.toString());
    }

    public boolean reviewAllows(BindingRecord record) {
        return reviewAllows(record.socialId(), record.protocol(), record.connectionId(), record.groupId());
    }

    public boolean reviewAllows(String socialId, String protocol, String connectionId, String groupId) {
        if (!review.settings().registrationReviewEnabled()) return true;
        if (!"official".equals(protocol) && !"milky".equals(protocol)) return false;
        var identity = new PluginMessagingIdentity(protocol, "milky".equals(protocol) ? "qq" : "member_openid",
                socialId, null, groupId, connectionId);
        if (!usable(identity)) return false;
        return users().findByMessagingIdentity(identity)
                .filter(user -> users().listMessagingIdentities(user.id()).stream()
                        .anyMatch(stored -> sameMessagingIdentity(stored, identity)))
                .isPresent() && reviewAllows(identity);
    }

    public java.util.Map<String, Object> options(Long owner) {
        var records = bindings.siteRecords(owner);
        var profiles = skin().orElseThrow(() -> QqRobotException.unavailable("官网角色服务暂不可用"))
                .findProfilesByOwner(owner.toString()).stream()
                .filter(row -> owner.toString().equals(row.ownerId()))
                .map(PluginSkinProfile::name).toList();
        return java.util.Map.of("primary", bindings.protectedPrimary(owner, records), "bound", records.stream().map(BindingRecord::playerName).toList(),
                "profiles", profiles, "history", bindings.unlinkHistory(owner),
                "allowUnbind", bindings.allowSelfUnbind());
    }

    public BindingService.BindOutcome addProfile(Long owner, String player) {
        var ids = users().listMessagingIdentities(owner).stream()
                .filter(WebsiteGameBinding::usable).filter(value -> confirmedOwner(value, owner)).distinct().toList();
        if (ids.isEmpty()) throw QqRobotException.conflict("请先在官网验证机器人消息身份");
        if (ids.size() > 1) {
            var existing = bindings.siteRecords(owner);
            if (!existing.isEmpty()) {
                var primary = existing.getFirst();
                ids = ids.stream().filter(id -> primary.ownedBy(id.identity(), id.protocol(), id.connectionId(), id.groupOpenid())).toList();
            }
            if (ids.size() != 1) throw QqRobotException.conflict("已关联多个消息身份，请在目标群发送「添加小号 游戏ID」");
        }
        return addProfile(ids.getFirst(), player);
    }

    private boolean reviewAllows(PluginMessagingIdentity identity) {
        return !review.settings().registrationReviewEnabled() || review.status(identity).approved();
    }

    private boolean confirmedOwner(PluginMessagingIdentity identity, Long owner) {
        return users().findByMessagingIdentity(identity)
                .map(profile -> Objects.equals(owner, profile.id())).orElse(false);
    }

    private Optional<PluginSkinService> skin() {
        return context.dependencyAvailable(SKIN) ? context.service(SKIN, PluginSkinService.class) : Optional.empty();
    }

    private static Long ownerId(String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,18}")) return null;
        try {
            return Long.valueOf(id);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    static boolean usable(PluginMessagingIdentity identity) {
        if (identity == null || identity.identity() == null || identity.identity().isBlank()) return false;
        if ("milky".equals(identity.protocol())) return "qq".equals(identity.identityType());
        return "official".equals(identity.protocol()) && "member_openid".equals(identity.identityType())
                && identity.groupOpenid() != null && !identity.groupOpenid().isBlank()
                && identity.connectionId() != null && !identity.connectionId().isBlank();
    }

    static boolean sameMessagingIdentity(PluginMessagingIdentity stored, PluginMessagingIdentity incoming) {
        if (!usable(stored) || !stored.protocol().equals(incoming.protocol())
                || !stored.identity().equals(incoming.identity())) return false;
        return "milky".equals(stored.protocol()) || (stored.connectionId().equals(incoming.connectionId())
                && stored.groupOpenid().equals(incoming.groupOpenid())
                && (incoming.appId() == null || incoming.appId().isBlank() || Objects.equals(stored.appId(), incoming.appId())));
    }
}

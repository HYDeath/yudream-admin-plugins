package online.yudream.plugin.qqrobot.application.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import online.yudream.plugin.qqrobot.domain.BindSettings;

/**
 * 「本人在 QQ 群内才能进服」（默认关闭）。主号与小号看同一个官网账号；从未关联过 QQ 群的老玩家按单独的设置处理。
 * 官网账号查不到等临时故障由调用方给出「稍后重试」，这里不把它当成不在群内。
 */
public final class GroupEntryGate {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final String HOW = "到官网获取 6 位验证码，填进 QQ 群的入群申请，通过后即可进服。";

    static final String LEGACY_GONE = "你的 QQ 绑定已失效（可能退过群），主号和小号暂时不能进服。\n账号、游戏 ID 和存档都还在：用原来的 QQ 登录官网，在「绑定」里复制 6 位验证码，\n填进 QQ 群的入群申请，通过后立即恢复。";

    private final SettingsService settings;
    private final QqLinkService links;
    private final Clock clock;

    public GroupEntryGate(SettingsService settings, QqLinkService links, Clock clock) {
        this.settings = settings;
        this.links = links;
        this.clock = clock;
    }

    public boolean required() {
        return settings.bindSettings().groupEntryRequired();
    }

    /** 不是官网角色的游戏档案（老玩家，尚未在官网建立关联）。 */
    public Optional<String> refuseUnknownPlayer() {
        var current = settings.bindSettings();
        return !current.groupEntryRequired() || exempt(current) ? Optional.empty()
                : Optional.of("进服需要先加入 QQ 群。请在官网注册并通过审核，关联这个游戏角色后，再" + HOW);
    }

    public Optional<String> refuse(Long owner, String standing, long knownSince) {
        var current = settings.bindSettings();
        if (!current.groupEntryRequired()) return Optional.empty();
        var account = accountRefusal(standing);
        if (account.isPresent()) return account;
        return switch (links.presence(owner)) {
            case IN -> Optional.empty();
            case PENDING -> Optional.of("你的入群申请已通过，正式进入 QQ 群后即可进服。\n如果已经在群里，请在群里发一句话再试。");
            case OUT -> Optional.of("你现在不在服务器 QQ 群里，主号和小号都不能进服。\n请重新申请加入 QQ 群，进群后即可进服。");
            case NEVER -> links.legacyState(owner) == LegacyMembers.State.GONE ? Optional.of(LEGACY_GONE)
                    : knownSince > 0 && knownSince < current.groupEntrySince() && exempt(current) ? Optional.empty()
                    : Optional.of("进服需要先加入 QQ 群。请" + HOW);
        };
    }

    private boolean exempt(BindSettings current) {
        return switch (current.groupEntryUnlinked()) {
            case BindSettings.UNLINKED_ALLOW -> true;
            case BindSettings.UNLINKED_UNTIL -> !LocalDate.now(clock.withZone(ZONE)).isAfter(LocalDate.parse(current.groupEntryUnlinkedUntil()));
            default -> false;
        };
    }

    /** 官网账号本身不能放行的原因；入群申请与进服共用。standing 为 WebsiteAccounts.Standing 的名称。 */
    public static Optional<String> accountRefusal(String standing) {
        return switch (standing) {
            case "APPROVED" -> Optional.empty();
            case "NOT_APPROVED" -> Optional.of("官网账号还没有通过审核，请先到官网完成审核");
            case "RESTRICTED", "DISABLED" -> Optional.of("官网账号当前受限，请联系管理员");
            default -> throw new IllegalStateException("未知的官网账号状态");
        };
    }
}

package online.yudream.base.plugin.mcguild.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildBinding;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildMember;
import online.yudream.base.plugin.mcguild.domain.repo.GuildRepository;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;
import online.yudream.base.plugin.mcguild.infrastructure.repository.GuildDocumentRepository;

/**
 * 站点用户 ↔ Minecraft UUID 的绑定。
 *
 * <p>绑定是 LOGO 自助上传的信任根：上传端点不接受任何 UUID 入参，只取这里
 * 已通过（APPROVED）的绑定。这样即使前端被篡改，也只能改「自己绑定 UUID 所属的公会」。</p>
 *
 * <p>申请时做两道弱校验：UUID 必须出现在当前快照的某个公会里，且填写的玩家名与快照中
 * 该 UUID 的名字一致。这挡不住所有冒名（快照是公开数据），所以默认还要求管理员审核，
 * 由 {@code bindingApprovalRequired} 控制是否跳过。</p>
 */
public class GuildBindingService {

    private final GuildRepository repository;
    private final GuildSettingsService settingsService;

    public GuildBindingService(GuildRepository repository, GuildSettingsService settingsService) {
        this.repository = repository;
        this.settingsService = settingsService;
    }

    /** 申请/更新绑定。返回落库后的绑定（可能是待审核或已通过）。 */
    public GuildBinding submit(String userId, String playerUuid, String playerName) {
        String uid = requireUserId(userId);
        String uuid = GuildMember.normalizeUuid(playerUuid);
        if (uuid.isEmpty()) {
            throw new IllegalArgumentException("请填写 Minecraft 玩家 UUID");
        }
        String name = playerName == null ? "" : playerName.trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("请填写游戏内玩家名");
        }
        Guild guild = findGuildOf(uuid)
                .orElseThrow(() -> new IllegalArgumentException("公会数据里找不到该 UUID，请先确认已加入某个公会并等待数据同步"));
        GuildMember member = guild.memberOf(uuid);
        if (member == null || !member.name().equalsIgnoreCase(name)) {
            throw new IllegalArgumentException("玩家名与公会数据不一致，请核对后重试（改过名请等待数据同步）");
        }
        GuildSettings settings = settingsService.settings();
        long now = System.currentTimeMillis();
        GuildBinding binding = GuildBinding.pending(uid, uuid, member.name(), guild.guildId(), now);
        if (!settings.bindingApprovalRequired()) {
            binding = binding.approved(now, "");
        }
        repository.saveBinding(binding);
        return binding;
    }

    public Optional<GuildBinding> find(String userId) {
        if (userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        return repository.findBinding(userId);
    }

    /** 当前用户已通过审核的 UUID；未绑定或待审核返回空串。 */
    public String approvedUuid(String userId) {
        return find(userId).filter(GuildBinding::approvedBinding).map(GuildBinding::playerUuid).orElse("");
    }

    public List<GuildBinding> list(String status, int page, int size) {
        return repository.findBindings(status, page, size);
    }

    public long count(String status) {
        return repository.countBindings(status);
    }

    public GuildBinding review(String userId, boolean approve, String reviewerId) {
        GuildBinding current = repository.findBinding(userId)
                .orElseThrow(() -> new IllegalArgumentException("绑定申请不存在"));
        long now = System.currentTimeMillis();
        GuildBinding next = approve
                ? current.approved(now, reviewerId == null ? "" : reviewerId)
                : current.rejected(now, reviewerId == null ? "" : reviewerId);
        repository.saveBinding(next);
        return next;
    }

    /** 管理员直接绑定/改绑（信任管理员判断，跳过玩家名比对）。 */
    public GuildBinding bindByAdmin(String userId, String playerUuid, boolean approve, String reviewerId) {
        String uid = requireUserId(userId);
        String uuid = GuildMember.normalizeUuid(playerUuid);
        if (uuid.isEmpty()) {
            throw new IllegalArgumentException("请填写 Minecraft 玩家 UUID");
        }
        String name = findGuildOf(uuid).map(guild -> {
            GuildMember member = guild.memberOf(uuid);
            return member == null ? "" : member.name();
        }).orElse("");
        long now = System.currentTimeMillis();
        GuildBinding binding = new GuildBinding(uid, uuid, name, GuildBinding.PENDING, "", now, 0, "");
        if (approve) {
            binding = binding.approved(now, reviewerId == null ? "" : reviewerId);
        }
        repository.saveBinding(binding);
        return binding;
    }

    /** 在当前快照里找该 UUID 所在的第一个公会。 */
    private Optional<Guild> findGuildOf(String uuid) {
        for (Guild guild : repository.findAllGuilds()) {
            if (!uuid.isEmpty() && guild.memberOf(uuid) != null) {
                return Optional.of(guild);
            }
        }
        return Optional.empty();
    }

    static String requireUserId(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("请先登录");
        }
        return userId.trim();
    }

    /** 供测试/装配使用：暴露底层仓储类型，避免上层直接依赖具体实现。 */
    static GuildRepository asRepository(GuildDocumentRepository repository) {
        return repository;
    }

    /** 批量统计：供后台概览卡片。 */
    public List<String> pendingUserIds() {
        List<String> ids = new ArrayList<>();
        for (GuildBinding binding : repository.findAllBindings()) {
            if (!binding.approvedBinding() && GuildBinding.PENDING.equals(binding.status())) {
                ids.add(binding.userId());
            }
        }
        return ids;
    }
}

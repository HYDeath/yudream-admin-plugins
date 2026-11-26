package online.yudream.base.plugin.mcguild.application.service;

import java.util.ArrayList;
import java.util.List;
import online.yudream.base.plugin.mcguild.application.dto.GuildViews;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildMember;
import online.yudream.base.plugin.mcguild.domain.repo.GuildRepository;
import online.yudream.base.plugin.mcguild.domain.service.GuildPermissions;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildRole;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;
import online.yudream.base.plugin.mcguild.domain.valobj.SyncState;

/**
 * 公会读模型：总览、详情、排行榜与站点元信息。
 *
 * <p>公会总量通常在几百到几千，且宿主文档存储不支持排序查询，因此这里一次性读出并按
 * 内存排序分页——比逐条查询更简单，也保证「排序 + 翻页」的结果稳定。</p>
 */
public class GuildQueryService {

    private final GuildRepository repository;
    private final GuildSettingsService settingsService;
    private final GuildBindingService bindings;

    public GuildQueryService(GuildRepository repository, GuildSettingsService settingsService,
                             GuildBindingService bindings) {
        this.repository = repository;
        this.settingsService = settingsService;
        this.bindings = bindings;
    }

    public GuildViews.Page<GuildViews.Summary> list(String keyword, String sort, int page, int size) {
        GuildSettings settings = settingsService.settings();
        String effectiveSort = sort == null || sort.isBlank() ? settings.defaultSort() : sort;
        List<Guild> guilds = sortedFiltered(keyword, effectiveSort);
        List<Guild> slice = Guild.page(guilds, page, size);
        List<GuildViews.Summary> records = new ArrayList<>(slice.size());
        for (Guild guild : slice) {
            records.add(GuildViews.Summary.of(guild));
        }
        return new GuildViews.Page<>(records, guilds.size(), page <= 0 ? 1 : page, size <= 0 ? 20 : size);
    }

    /** 排行榜：前 limit 名，名次从 1 开始。 */
    public List<GuildViews.RankingEntry> ranking(String sort, int limit) {
        GuildSettings settings = settingsService.settings();
        String effectiveSort = sort == null || sort.isBlank() ? settings.defaultSort() : sort;
        int safeLimit = limit <= 0 ? 10 : Math.min(limit, 100);
        List<Guild> guilds = sortedFiltered(null, effectiveSort);
        List<GuildViews.RankingEntry> entries = new ArrayList<>(Math.min(safeLimit, guilds.size()));
        for (int i = 0; i < guilds.size() && i < safeLimit; i++) {
            entries.add(new GuildViews.RankingEntry(i + 1, GuildViews.Summary.of(guilds.get(i))));
        }
        return entries;
    }

    /** 详情：公会不存在返回 null（由控制器转 404）。 */
    public GuildViews.Detail detail(String guildId, String viewerUserUuid) {
        GuildSettings settings = settingsService.settings();
        return repository.findGuild(guildId).map(guild -> detailOf(guild, viewerUserUuid, settings)).orElse(null);
    }

    public GuildViews.Detail detailOf(Guild guild, String viewerUserUuid, GuildSettings settings) {
        GuildSettings effective = settings == null ? settingsService.settings() : settings;
        List<GuildViews.MemberView> members = new ArrayList<>(guild.members().size());
        for (GuildMember member : guild.members()) {
            members.add(GuildViews.MemberView.of(member, effective));
        }
        GuildPermissions.Identity identity = GuildPermissions.identityOf(guild, viewerUserUuid, effective);
        return new GuildViews.Detail(GuildViews.Summary.of(guild), members, identity.role().name(),
                effective.termOf(identity.role()), GuildPermissions.canEditLogo(guild, viewerUserUuid, effective));
    }

    /** 当前登录用户绑定的 UUID（未绑定返回空串）。 */
    public String viewerUuid(String userId) {
        return bindings.approvedUuid(userId);
    }

    public GuildViews.SiteMeta meta() {
        GuildSettings settings = settingsService.settings();
        return new GuildViews.SiteMeta(settings.siteTitle(), settings.publicEnabled(), settings.defaultSort(),
                settings.terms(), settings.logoUploadEnabled());
    }

    public SyncState syncState() {
        return repository.findSyncState().orElseGet(SyncState::empty);
    }

    /** 当前用户自己所属的公会（详情页入口用；可能为空）。 */
    public List<GuildViews.Summary> myGuilds(String userId) {
        String uuid = bindings.approvedUuid(userId);
        if (uuid.isEmpty()) {
            return List.of();
        }
        List<GuildViews.Summary> result = new ArrayList<>();
        for (Guild guild : repository.findAllGuilds()) {
            if (guild.memberOf(uuid) != null) {
                result.add(GuildViews.Summary.of(guild));
            }
        }
        return result;
    }

    /** 语义角色（供控制器判断上传资格）。 */
    public GuildRole roleIn(String guildId, String userUuid) {
        GuildSettings settings = settingsService.settings();
        return repository.findGuild(guildId)
                .map(guild -> GuildPermissions.identityOf(guild, userUuid, settings).role())
                .orElse(GuildRole.NONE);
    }

    private List<Guild> sortedFiltered(String keyword, String sort) {
        List<Guild> guilds = new ArrayList<>(repository.findAllGuilds());
        if (keyword != null && !keyword.isBlank()) {
            guilds.removeIf(guild -> !guild.matchesKeyword(keyword));
        }
        guilds.sort(Guild.comparator(sort));
        return guilds;
    }
}

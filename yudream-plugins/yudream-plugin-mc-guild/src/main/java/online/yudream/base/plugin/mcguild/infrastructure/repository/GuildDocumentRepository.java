package online.yudream.base.plugin.mcguild.infrastructure.repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildBinding;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildMember;
import online.yudream.base.plugin.mcguild.domain.repo.GuildRepository;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;
import online.yudream.base.plugin.mcguild.domain.valobj.SyncState;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 宿主文档存储实现。
 *
 * <p>注意宿主 {@code findAll/findByField} 单页上限 200 且按 _id 字典序翻页，超过上限会静默截断
 * （参见 mc-wiki 的踩坑记录），因此这里统一按 200 逐页扫，并设置页数上限避免异常数据把
 * 一次请求拖成无限循环。</p>
 */
public class GuildDocumentRepository implements GuildRepository {

    private static final String GUILDS = "guilds";
    private static final String SETTINGS = "settings";
    private static final String BINDINGS = "bindings";
    private static final String SYNC_STATE = "sync-state";
    private static final String SETTINGS_ID = "settings";
    private static final String SYNC_ID = "sync";

    /** 宿主文档存储单页上限。 */
    private static final int PAGE_SIZE = 200;
    /** 最多少页：10000 条上限，远超一般服务器的公会数。 */
    private static final int MAX_PAGES = 50;

    private final PluginDocumentStore documents;

    public GuildDocumentRepository(PluginDocumentStore documents) {
        this.documents = documents;
    }

    /* ---------- 设置 ---------- */

    @Override
    public Optional<GuildSettings> findSettings() {
        return documents.findById(SETTINGS, SETTINGS_ID).map(GuildDocuments::toSettings);
    }

    @Override
    public void saveSettings(GuildSettings settings) {
        documents.save(SETTINGS, SETTINGS_ID, GuildDocuments.fromSettings(settings));
    }

    /* ---------- 公会快照 ---------- */

    @Override
    public Optional<Guild> findGuild(String guildId) {
        if (guildId == null || guildId.isBlank()) {
            return Optional.empty();
        }
        return documents.findById(GUILDS, guildId.trim()).map(GuildDocuments::toGuild);
    }

    @Override
    public List<Guild> findAllGuilds() {
        List<Guild> guilds = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            List<Map<String, Object>> rows = documents.findAll(GUILDS, page, PAGE_SIZE);
            if (rows == null || rows.isEmpty()) {
                break;
            }
            for (Map<String, Object> row : rows) {
                guilds.add(GuildDocuments.toGuild(row));
            }
            if (rows.size() < PAGE_SIZE) {
                break;
            }
        }
        return guilds;
    }

    @Override
    public int replaceAllGuilds(List<Guild> guilds) {
        Set<String> incoming = new LinkedHashSet<>();
        List<Guild> safe = guilds == null ? List.of() : guilds;
        for (Guild guild : safe) {
            if (guild.guildId().isEmpty()) {
                continue;
            }
            incoming.add(guild.guildId());
            documents.save(GUILDS, guild.guildId(), GuildDocuments.fromGuild(guild));
        }
        int removed = 0;
        for (Guild existing : findAllGuilds()) {
            if (!incoming.contains(existing.guildId())) {
                documents.delete(GUILDS, existing.guildId());
                removed++;
            }
        }
        return removed;
    }

    @Override
    public void saveGuild(Guild guild) {
        if (guild == null || guild.guildId().isEmpty()) {
            return;
        }
        documents.save(GUILDS, guild.guildId(), GuildDocuments.fromGuild(guild));
    }

    /* ---------- 同步状态 ---------- */

    @Override
    public Optional<SyncState> findSyncState() {
        return documents.findById(SYNC_STATE, SYNC_ID).map(GuildDocuments::toSyncState);
    }

    @Override
    public void saveSyncState(SyncState state) {
        documents.save(SYNC_STATE, SYNC_ID, GuildDocuments.fromSyncState(state));
    }

    /* ---------- 绑定 ---------- */

    @Override
    public Optional<GuildBinding> findBinding(String userId) {
        if (userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        return documents.findById(BINDINGS, userId.trim()).map(GuildDocuments::toBinding);
    }

    @Override
    public List<GuildBinding> findBindings(String status, int page, int size) {
        int safeSize = size <= 0 ? 20 : Math.min(size, 200);
        int safePage = page <= 0 ? 1 : page;
        List<Map<String, Object>> rows = status == null || status.isBlank()
                ? documents.findAll(BINDINGS, safePage, safeSize)
                : documents.findByField(BINDINGS, "status", status.trim(), safePage, safeSize);
        List<GuildBinding> bindings = new ArrayList<>();
        if (rows != null) {
            for (Map<String, Object> row : rows) {
                bindings.add(GuildDocuments.toBinding(row));
            }
        }
        return bindings;
    }

    @Override
    public long countBindings(String status) {
        if (status == null || status.isBlank()) {
            return documents.count(BINDINGS);
        }
        long count = 0;
        for (int page = 1; page <= MAX_PAGES; page++) {
            List<Map<String, Object>> rows = documents.findByField(BINDINGS, "status", status.trim(), page, PAGE_SIZE);
            if (rows == null || rows.isEmpty()) {
                break;
            }
            count += rows.size();
            if (rows.size() < PAGE_SIZE) {
                break;
            }
        }
        return count;
    }

    @Override
    public List<GuildBinding> findAllBindings() {
        List<GuildBinding> bindings = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            List<Map<String, Object>> rows = documents.findAll(BINDINGS, page, PAGE_SIZE);
            if (rows == null || rows.isEmpty()) {
                break;
            }
            for (Map<String, Object> row : rows) {
                bindings.add(GuildDocuments.toBinding(row));
            }
            if (rows.size() < PAGE_SIZE) {
                break;
            }
        }
        return bindings;
    }

    @Override
    public void saveBinding(GuildBinding binding) {
        if (binding == null || binding.userId().isEmpty()) {
            return;
        }
        documents.save(BINDINGS, binding.userId(), GuildDocuments.fromBinding(binding));
    }

    /* ---------- 文档映射 ---------- */

    static final class GuildDocuments {

        private GuildDocuments() {
        }

        static Map<String, Object> fromSettings(GuildSettings settings) {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("publicEnabled", settings.publicEnabled());
            doc.put("siteTitle", settings.siteTitle());
            doc.put("defaultSort", settings.defaultSort());
            doc.put("leaderTerm", settings.leaderTerm());
            doc.put("officerTerm", settings.officerTerm());
            doc.put("memberTerm", settings.memberTerm());
            doc.put("defaultRoleTerm", settings.defaultRoleTerm());
            doc.put("leaderRanks", new ArrayList<>(settings.leaderRanks()));
            doc.put("officerRanks", new ArrayList<>(settings.officerRanks()));
            doc.put("sourceUrl", settings.sourceUrl());
            doc.put("syncIntervalMinutes", settings.syncIntervalMinutes());
            doc.put("logoUploadEnabled", settings.logoUploadEnabled());
            doc.put("bindingApprovalRequired", settings.bindingApprovalRequired());
            doc.put("logoMaxBytes", settings.logoMaxBytes());
            doc.put("logoMaxPixels", settings.logoMaxPixels());
            doc.put("logoAllowedTypes", new ArrayList<>(settings.logoAllowedTypes()));
            doc.put("logoUploadRoles", new ArrayList<>(settings.logoUploadRoles()));
            return doc;
        }

        static GuildSettings toSettings(Map<String, Object> doc) {
            GuildSettings defaults = GuildSettings.defaults();
            return new GuildSettings(
                    bool(doc, "publicEnabled", defaults.publicEnabled()),
                    str(doc, "siteTitle", defaults.siteTitle()),
                    str(doc, "defaultSort", defaults.defaultSort()),
                    str(doc, "leaderTerm", defaults.leaderTerm()),
                    str(doc, "officerTerm", defaults.officerTerm()),
                    str(doc, "memberTerm", defaults.memberTerm()),
                    str(doc, "defaultRoleTerm", defaults.defaultRoleTerm()),
                    list(doc, "leaderRanks", defaults.leaderRanks()),
                    list(doc, "officerRanks", defaults.officerRanks()),
                    str(doc, "sourceUrl", defaults.sourceUrl()),
                    integer(doc, "syncIntervalMinutes", defaults.syncIntervalMinutes()),
                    bool(doc, "logoUploadEnabled", defaults.logoUploadEnabled()),
                    bool(doc, "bindingApprovalRequired", defaults.bindingApprovalRequired()),
                    integer(doc, "logoMaxBytes", defaults.logoMaxBytes()),
                    integer(doc, "logoMaxPixels", defaults.logoMaxPixels()),
                    list(doc, "logoAllowedTypes", defaults.logoAllowedTypes()),
                    list(doc, "logoUploadRoles", defaults.logoUploadRoles()));
        }

        static Map<String, Object> fromGuild(Guild guild) {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("guildId", guild.guildId());
            doc.put("name", guild.name());
            doc.put("tag", guild.tag());
            doc.put("leaderUuid", guild.leaderUuid());
            doc.put("leaderName", guild.leaderName());
            doc.put("level", guild.level());
            doc.put("experience", guild.experience());
            doc.put("contribution", guild.contribution());
            doc.put("slogan", guild.slogan());
            // logoKey 由本站写（上传后回写快照），因此同步时不能覆盖：调用方负责传入已存在的 key。
            doc.put("logoKey", guild.logoKey());
            doc.put("createdAt", guild.createdAt());
            List<Map<String, Object>> members = new ArrayList<>();
            for (GuildMember member : guild.members()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("uuid", member.uuid());
                row.put("name", member.name());
                row.put("rank", member.rank());
                row.put("contribution", member.contribution());
                row.put("joinedAt", member.joinedAt());
                members.add(row);
            }
            doc.put("members", members);
            return doc;
        }

        @SuppressWarnings("unchecked")
        static Guild toGuild(Map<String, Object> doc) {
            List<GuildMember> members = new ArrayList<>();
            Object rawMembers = doc.get("members");
            if (rawMembers instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> map) {
                        Map<String, Object> row = (Map<String, Object>) map;
                        members.add(new GuildMember(str(row, "uuid", ""), str(row, "name", ""),
                                str(row, "rank", ""), number(row, "contribution", 0L),
                                number(row, "joinedAt", 0L)));
                    }
                }
            }
            return new Guild(
                    str(doc, "guildId", ""),
                    str(doc, "name", ""),
                    str(doc, "tag", ""),
                    str(doc, "leaderUuid", ""),
                    str(doc, "leaderName", ""),
                    (int) number(doc, "level", 0L),
                    number(doc, "experience", 0L),
                    number(doc, "contribution", 0L),
                    str(doc, "slogan", ""),
                    str(doc, "logoKey", ""),
                    number(doc, "createdAt", 0L),
                    members);
        }

        static Map<String, Object> fromSyncState(SyncState state) {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("lastSyncedAt", state.lastSyncedAt());
            doc.put("guildCount", state.guildCount());
            doc.put("memberCount", state.memberCount());
            doc.put("source", state.source());
            doc.put("ok", state.ok());
            doc.put("message", state.message());
            return doc;
        }

        static SyncState toSyncState(Map<String, Object> doc) {
            return new SyncState(number(doc, "lastSyncedAt", 0L), (int) number(doc, "guildCount", 0L),
                    (int) number(doc, "memberCount", 0L), str(doc, "source", ""),
                    bool(doc, "ok", true), str(doc, "message", ""));
        }

        static Map<String, Object> fromBinding(GuildBinding binding) {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("userId", binding.userId());
            doc.put("playerUuid", binding.playerUuid());
            doc.put("playerName", binding.playerName());
            doc.put("status", binding.status());
            doc.put("guildId", binding.guildId());
            doc.put("requestedAt", binding.requestedAt());
            doc.put("reviewedAt", binding.reviewedAt());
            doc.put("reviewedBy", binding.reviewedBy());
            return doc;
        }

        static GuildBinding toBinding(Map<String, Object> doc) {
            return new GuildBinding(
                    str(doc, "userId", ""),
                    str(doc, "playerUuid", ""),
                    str(doc, "playerName", ""),
                    str(doc, "status", GuildBinding.PENDING),
                    str(doc, "guildId", ""),
                    number(doc, "requestedAt", 0L),
                    number(doc, "reviewedAt", 0L),
                    str(doc, "reviewedBy", ""));
        }

        /* ---------- 宽松取值 ---------- */

        static String str(Map<String, Object> doc, String key, String fallback) {
            Object value = doc.get(key);
            if (value == null) {
                return fallback;
            }
            String text = String.valueOf(value);
            return text.isBlank() ? fallback : text;
        }

        static long number(Map<String, Object> doc, String key, long fallback) {
            Object value = doc.get(key);
            if (value instanceof Number number) {
                return number.longValue();
            }
            if (value == null) {
                return fallback;
            }
            try {
                return Long.parseLong(String.valueOf(value).trim());
            } catch (NumberFormatException e) {
                return fallback;
            }
        }

        static int integer(Map<String, Object> doc, String key, int fallback) {
            return (int) number(doc, key, fallback);
        }

        static boolean bool(Map<String, Object> doc, String key, boolean fallback) {
            Object value = doc.get(key);
            if (value instanceof Boolean flag) {
                return flag;
            }
            if (value == null) {
                return fallback;
            }
            return "true".equalsIgnoreCase(String.valueOf(value).trim());
        }

        static List<String> list(Map<String, Object> doc, String key, List<String> fallback) {
            Object value = doc.get(key);
            if (!(value instanceof List<?> raw)) {
                return fallback;
            }
            List<String> result = new ArrayList<>();
            for (Object item : raw) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    result.add(String.valueOf(item).trim());
                }
            }
            return result.isEmpty() ? fallback : result;
        }
    }
}

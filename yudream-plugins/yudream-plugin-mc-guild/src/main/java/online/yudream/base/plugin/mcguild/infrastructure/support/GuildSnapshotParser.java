package online.yudream.base.plugin.mcguild.infrastructure.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildMember;

/**
 * PlayerGuild 公会数据导出解析器。
 *
 * <p>接受两种外层形态，都是「一次全量快照」：</p>
 * <ul>
 *   <li>数组：{@code [{"id": "...", "name": "...", "members": [...]}]}</li>
 *   <li>对象：{@code {"guilds": [...]} }（也接受 {@code data} / {@code records} 包裹）</li>
 * </ul>
 *
 * <p>字段名对多种来源保持宽容（驼峰/下划线/PlayerGuild 的 YAML 命名），
 * 但**必须**有可用的公会标识；缺 id 的公会跳过而不中断整份快照，
 * 让一份导出里的坏行不至于让整站公会页变空。</p>
 */
public final class GuildSnapshotParser {

    private final ObjectMapper mapper;

    public GuildSnapshotParser(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * @param json     快照 JSON 文本
     * @param maxGuilds 单次快照允许的公会数上限（防误传超大文件把文档存储打满）
     */
    public List<Guild> parse(String json, int maxGuilds) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("快照内容为空");
        }
        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("快照不是合法 JSON：" + e.getMessage());
        }
        JsonNode guilds = guildsNode(root);
        if (guilds == null || !guilds.isArray()) {
            throw new IllegalArgumentException("快照缺少公会列表：应为数组或含 guilds/data/records 数组的对象");
        }
        int limit = maxGuilds <= 0 ? 5000 : maxGuilds;
        List<Guild> result = new ArrayList<>();
        for (JsonNode node : guilds) {
            if (result.size() >= limit) {
                throw new IllegalArgumentException("公会数超过上限 " + limit + "，请拆分快照或调整上限");
            }
            Guild guild = parseGuild(node);
            if (guild != null) {
                result.add(guild);
            }
        }
        return result;
    }

    private JsonNode guildsNode(JsonNode root) {
        if (root == null) {
            return null;
        }
        if (root.isArray()) {
            return root;
        }
        for (String key : new String[]{"guilds", "data", "records", "list"}) {
            JsonNode node = root.get(key);
            if (node != null && node.isArray()) {
                return node;
            }
        }
        return root.get("guilds");
    }

    private Guild parseGuild(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        String id = text(node, "id", "guildId", "guild_id", "code");
        if (id.isEmpty()) {
            // 没有稳定标识的公会无法按 id 存读，也无法作为 LOGO 的归属锚点，直接跳过。
            return null;
        }
        String name = text(node, "name", "guildName", "guild_name", "displayName");
        String tag = text(node, "tag", "prefix", "shortName", "short_name");
        String leaderUuid = text(node, "leaderUuid", "leader_uuid", "ownerUuid", "owner_uuid", "presidentUuid");
        String leaderName = text(node, "leaderName", "leader_name", "ownerName", "owner_name", "president");
        int level = (int) number(node, 0L, "level", "guildLevel", "guild_level");
        long experience = number(node, 0L, "experience", "exp", "guildExperience", "guild_experience");
        long contribution = number(node, 0L, "contribution", "totalContribution", "total_contribution",
                "points", "totalPoints");
        String slogan = text(node, "slogan", "description", "notice", "intro", "motto");
        long createdAt = number(node, 0L, "createdAt", "created_at", "createTime", "create_time", "foundedAt");
        List<GuildMember> members = parseMembers(node.get("members"));
        if (leaderName.isEmpty()) {
            for (GuildMember member : members) {
                if (!leaderUuid.isEmpty() && member.samePlayer(leaderUuid)) {
                    leaderName = member.name();
                    break;
                }
            }
        }
        return new Guild(id, name, tag, leaderUuid, leaderName, level, experience, contribution, slogan, "",
                createdAt, members);
    }

    private List<GuildMember> parseMembers(JsonNode node) {
        List<GuildMember> members = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return members;
        }
        for (JsonNode item : node) {
            if (!item.isObject()) {
                continue;
            }
            String uuid = text(item, "uuid", "playerUuid", "player_uuid", "id", "playerId");
            if (uuid.isEmpty()) {
                continue;
            }
            String name = text(item, "name", "playerName", "player_name", "username");
            String rank = text(item, "rank", "role", "position", "title");
            long contribution = number(item, 0L, "contribution", "points", "score");
            long joinedAt = number(item, 0L, "joinedAt", "joined_at", "joinTime", "join_time");
            members.add(new GuildMember(uuid, name, rank, contribution, joinedAt));
        }
        return members;
    }

    private String text(JsonNode node, String... keys) {
        for (String key : keys) {
            JsonNode value = node.get(key);
            if (value != null && !value.isNull()) {
                String text = value.isValueNode() ? value.asText().trim() : "";
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return "";
    }

    private long number(JsonNode node, long fallback, String... keys) {
        for (String key : keys) {
            JsonNode value = node.get(key);
            if (value == null || value.isNull()) {
                continue;
            }
            if (value.isNumber()) {
                return value.asLong();
            }
            if (value.isTextual()) {
                try {
                    return Long.parseLong(value.asText().trim());
                } catch (NumberFormatException ignored) {
                    // 继续尝试下一个别名
                }
            }
        }
        return fallback;
    }
}

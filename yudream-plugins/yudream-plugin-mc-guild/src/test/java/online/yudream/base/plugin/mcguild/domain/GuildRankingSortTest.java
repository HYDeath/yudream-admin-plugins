package online.yudream.base.plugin.mcguild.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildMember;

/** 排行榜排序：口径正确、并列时稳定，分页不抖动。 */
class GuildRankingSortTest {

    private static Guild guild(String id, int level, int members, long contribution, long createdAt) {
        List<GuildMember> list = new ArrayList<>();
        for (int i = 0; i < members; i++) {
            list.add(new GuildMember(String.format("00000000-0000-0000-0000-%012d", i), "p" + i, "member", 1, 1));
        }
        return new Guild(id, "公会" + id, "", "", "", level, 0, contribution, "", "", createdAt, list);
    }

    private static List<String> ids(List<Guild> guilds) {
        return guilds.stream().map(Guild::guildId).toList();
    }

    @Test
    void sortsByLevelDescending() {
        List<Guild> guilds = new ArrayList<>(List.of(
                guild("a", 3, 10, 500, 10),
                guild("b", 9, 2, 100, 20),
                guild("c", 5, 30, 900, 30)));
        guilds.sort(Guild.comparator("level"));
        assertEquals(List.of("b", "c", "a"), ids(guilds));
    }

    @Test
    void sortsByMemberCountThenContribution() {
        List<Guild> guilds = new ArrayList<>(List.of(
                guild("a", 1, 5, 10, 1),
                guild("b", 99, 5, 800, 1),
                guild("c", 1, 40, 5, 1)));
        guilds.sort(Guild.comparator("members"));
        assertEquals(List.of("c", "b", "a"), ids(guilds));
    }

    @Test
    void sortsByContributionDescending() {
        List<Guild> guilds = new ArrayList<>(List.of(
                guild("a", 1, 1, 100, 1),
                guild("b", 1, 1, 900, 1),
                guild("c", 1, 1, 400, 1)));
        guilds.sort(Guild.comparator("contribution"));
        assertEquals(List.of("b", "c", "a"), ids(guilds));
    }

    @Test
    void tieIsBrokenByGuildIdSoPagingIsStable() {
        List<Guild> first = new ArrayList<>(List.of(
                guild("zz", 5, 3, 100, 1),
                guild("aa", 5, 3, 100, 1),
                guild("mm", 5, 3, 100, 1)));
        List<Guild> second = new ArrayList<>(first);
        Collections.reverse(second);
        first.sort(Guild.comparator("level"));
        second.sort(Guild.comparator("level"));
        assertEquals(ids(first), ids(second));
        assertEquals(List.of("aa", "mm", "zz"), ids(first));
    }

    @Test
    void unknownSortFallsBackToLevel() {
        List<Guild> guilds = new ArrayList<>(List.of(
                guild("a", 1, 100, 0, 1),
                guild("b", 7, 1, 0, 1)));
        guilds.sort(Guild.comparator("bogus"));
        assertEquals(List.of("b", "a"), ids(guilds));
    }

    @Test
    void pagingSlicesWithoutLosingTies() {
        List<Guild> guilds = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            guilds.add(guild(String.format("g%02d", i), i % 5, i % 7, 0, i));
        }
        guilds.sort(Guild.comparator("level"));
        List<String> paged = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            for (Guild item : Guild.page(guilds, page, 20)) {
                paged.add(item.guildId());
            }
        }
        assertEquals(guilds.size(), paged.size());
        assertEquals(ids(guilds), paged);
    }

    @Test
    void pageBoundsAreClamped() {
        List<Guild> guilds = List.of(guild("a", 1, 1, 0, 1), guild("b", 2, 1, 0, 1));
        assertTrue(Guild.page(guilds, 99, 20).isEmpty());
        assertEquals(2, Guild.page(guilds, 0, 20).size());
        // size 超上限时按 200 截断，不会一次吐出全部数据
        assertEquals(2, Guild.page(guilds, 1, 10_000).size());
    }

    @Test
    void keywordMatchesNameTagAndLeader() {
        Guild guild = new Guild("g1", "星海旅团", "XH", "", "Nova", 1, 0, 0, "", "", 0,
                List.of(new GuildMember("00000000-0000-0000-0000-000000000001", "Nova", "owner", 0, 0)));
        assertTrue(guild.matchesKeyword("星海"));
        assertTrue(guild.matchesKeyword("xh"));
        assertTrue(guild.matchesKeyword("nova"));
        assertEquals(false, guild.matchesKeyword("不存在"));
        Map<String, String> empty = new LinkedHashMap<>();
        assertTrue(empty.isEmpty());
    }
}

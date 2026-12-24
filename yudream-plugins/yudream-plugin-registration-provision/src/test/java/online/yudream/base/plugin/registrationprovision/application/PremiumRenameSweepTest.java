package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.registrationprovision.infrastructure.OfficialNames;
import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 巡检遇到官方限流时怎么接着查：不需要数据库。 */
class PremiumRenameSweepTest {
    /** 每批 10 个名字，P00 到 P34 共 4 批。 */
    final List<YgLoginProfiles.PremiumRole> roles = new ArrayList<>();
    final List<String> asked = new ArrayList<>();
    Predicate<String> refuse = first -> false;

    final YgLoginProfiles profiles = new YgLoginProfiles(uuid -> true) {
        @Override public boolean configured() { return true; }
        @Override public List<PremiumRole> premiumRoles() { return List.copyOf(roles); }
    };
    final OfficialNames official = new OfficialNames() {
        @Override public Optional<String> nameOf(String uuid) { throw new AssertionError("名字都没变，不该逐个查询"); }
        @Override public Map<String, Owner> ownersOf(Collection<String> names) {
            String first = names.iterator().next();
            asked.add(first);
            if (refuse.test(first)) throw new IllegalStateException("正版档案服务返回 429");
            Map<String, Owner> owners = new HashMap<>();
            roles.stream().filter(role -> names.contains(role.name()))
                    .forEach(role -> owners.put(role.name().toLowerCase(), new Owner(role.premiumId(), role.name())));
            return owners;
        }
    };
    final PremiumRenames renames;

    PremiumRenameSweepTest() {
        for (int i = 34; i >= 0; i--) {
            String id = "%032d".formatted(i);
            roles.add(new YgLoginProfiles.PremiumRole("1", id, id, "P%02d".formatted(i), "P%02d".formatted(i), false));
        }
        var store = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginDocumentStore.class},
                (p, m, a) -> { if (m.getName().equals("findById")) return Optional.empty(); throw new UnsupportedOperationException(m.getName()); });
        var context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginContext.class},
                (p, m, a) -> { if (m.getName().equals("service")) return Optional.empty(); throw new UnsupportedOperationException(m.getName()); });
        renames = new PremiumRenames(context, new ProvisionRepository(store), profiles, official, (o, u, n) -> { }, Runnable::run, () -> 0L);
        renames.paceMillis = renames.backoffMillis = 0;
    }

    @Test
    void sweepsEveryoneInAStableOrder() {
        renames.sweep();
        assertEquals(List.of("P00", "P10", "P20", "P30"), asked);
        asked.clear();
        renames.sweep();
        assertEquals(List.of("P00", "P10", "P20", "P30"), asked);
    }

    @Test
    void retriesTheSameBatchAfterARefusal() {
        int[] left = {2};
        refuse = first -> first.equals("P10") && left[0]-- > 0;
        renames.sweep();
        assertEquals(List.of("P00", "P10", "P10", "P10", "P20", "P30"), asked);
    }

    @Test
    void continuesNextRoundWhereItWasCutOff() {
        refuse = first -> first.compareTo("P20") >= 0;
        renames.sweep();
        assertEquals(List.of("P00", "P10", "P20", "P20", "P20"), asked);
        asked.clear();
        refuse = first -> false;
        renames.sweep();
        assertEquals(List.of("P20", "P30", "P05", "P15"), asked);
        asked.clear();
        renames.sweep();
        assertEquals(List.of("P00", "P10", "P20", "P30"), asked);
    }

    @Test
    void oneBadBatchDoesNotBlockTheOthersForever() {
        refuse = first -> first.equals("P20");
        renames.sweep();
        asked.clear();
        renames.sweep();
        assertEquals(List.of("P20", "P20", "P20"), asked);
        asked.clear();
        renames.sweep();
        assertEquals("P30", asked.get(0));
        assertEquals(4, asked.stream().distinct().count());
    }
}

package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.registrationprovision.infrastructure.OfficialNames;
import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles;
import online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.PremiumRole;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.spi.core.PluginContext;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;

/**
 * 正版玩家在 Mojang 改名后，让官网各处的名字跟上：登录库与官网映射、开通记录、皮肤站角色名、正版身份显示名。
 *
 * <p>只认官方 UUID，名字一律向官方核对。玩家用新名进服时代理会先改登录库，这里据此发现（{@link #healDrifted}），
 * 不依赖代理的通知，通知丢了也能自己恢复。还没进服的改名先不动，等代理按正版验证放行；
 * 例外是新名还被别的正版角色的旧名占着（两人互换、接用别人放弃的名字）：代理会按名字认错人而拒绝，
 * 玩家永远进不来，所以由 {@link #sweep} 找出来，把双方一起改到官方当前名。</p>
 */
public final class PremiumRenames {
    /** 开通记录里的主号名（由 {@link ProvisionService} 在自己的锁内更新）。 */
    public interface PrimaryNames {
        void follow(String owner, String profileUuid, String name);
    }

    private static final long MINUTE = 60_000L;
    /** 一次牵连的正版角色上限；正常只有一两个。 */
    private static final int MAX_CHAIN = 20;

    private record Seen(String name, long at) {}

    private final PluginContext context;
    private final ProvisionRepository repository;
    private final YgLoginProfiles profiles;
    private final OfficialNames official;
    private final PrimaryNames primaryNames;
    private final Executor background;
    private final LongSupplier clock;
    /** 官方 UUID → 下次可以再核对的时间：官方查不到或名字被占用时不必每分钟重试。 */
    private final Map<String, Long> retryAt = new ConcurrentHashMap<>();
    /** 改了名还没进服的角色（官方 UUID → 官方当前名），一天内巡检不再重复查询。 */
    private final Map<String, Seen> waiting = new ConcurrentHashMap<>();
    private final Map<String, Long> touched = new ConcurrentHashMap<>();
    /** 官方限流时一轮查不完，下一轮从这个官方 UUID 接着查，免得名单后面的人一直轮不到。 */
    private volatile String sweepFrom = "";
    /** 巡检两次请求的间隔、被拒绝后的等待；测试改为 0。 */
    long paceMillis = 2_000L;
    long backoffMillis = 60_000L;

    public PremiumRenames(PluginContext context, ProvisionRepository repository, YgLoginProfiles profiles,
                          OfficialNames official, PrimaryNames primaryNames, Executor background, LongSupplier clock) {
        this.context = context;
        this.repository = repository;
        this.profiles = profiles;
        this.official = official;
        this.primaryNames = primaryNames;
        this.background = background;
        this.clock = clock;
    }

    /** 代理已按新名放行、官网还是旧名的角色；平时一个都没有。 */
    public void healDrifted() {
        if (profiles.configured()) profiles.driftedPremiumRoles().forEach(this::attempt);
    }

    /** 玩家打开「我的角色」时顺手核对本人的正版角色，不用等下一轮，也不耽误页面。 */
    public void touch(String owner) {
        long now = clock.getAsLong();
        Long last = touched.get(owner);
        if (last != null && now - last < 10 * MINUTE) return;
        if (touched.size() > 5000) touched.clear();
        touched.put(owner, now);
        try {
            background.execute(() -> {
                try {
                    profiles.premiumRolesOf(owner).forEach(this::attempt);
                } catch (RuntimeException error) {
                    warn("正版改名核对失败 owner=" + owner, error);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopping) {
            // 插件正在停用
        }
    }

    /** 刚重新开通的角色：不受上面 10 分钟间隔限制，马上核对。 */
    public void recheck(String owner) {
        touched.remove(owner);
        touch(owner);
    }

    private void attempt(PremiumRole role) {
        Long next = retryAt.get(role.premiumId());
        if (next != null && clock.getAsLong() < next) return;
        try {
            if (settle(role, false).conflict() == null) retryAt.remove(role.premiumId());
            else retryAt.put(role.premiumId(), clock.getAsLong() + 30 * MINUTE);
        } catch (RuntimeException | LinkageError error) {
            retryAt.put(role.premiumId(), clock.getAsLong() + 5 * MINUTE);
            warn("正版改名核对失败，稍后重试 uuid=" + role.uuid() + " premium=" + role.premiumId(), error);
        }
    }

    /**
     * 巡检全部正版角色，按名字批量问官方，约 1000 个角色不到 100 次请求。
     * 名字仍属于本人的，顺便把其他各处对齐（上次没写完的在这里补上）；已不属于本人的，看是不是被旧名挡住。
     */
    public void sweep() {
        if (!profiles.configured()) return;
        var roles = new java.util.ArrayList<>(profiles.premiumRoles().stream().filter(role -> !role.drifted())
                .sorted(java.util.Comparator.comparing(PremiumRole::premiumId)).toList());
        String first = sweepFrom;
        java.util.Collections.rotate(roles, -(int) roles.stream().filter(role -> role.premiumId().compareTo(first) < 0).count());
        int from = 0;
        int failures = 0;
        boolean progressed = false;
        while (from < roles.size() && !Thread.currentThread().isInterrupted()) {
            try {
                sweepBatch(roles.subList(from, Math.min(roles.size(), from + OfficialNames.BATCH)));
                from += OfficialNames.BATCH;
                failures = 0;
                progressed = true;
                pause(paceMillis);
            } catch (RuntimeException | LinkageError error) {
                warn("正版名巡检有一批没有完成，稍后重试", error);
                if (++failures == 3) break;
                pause(backoffMillis);
            }
        }
        // 本轮一开始就过不去的那一批先跳过，不能每轮都卡在它这里
        int next = from >= roles.size() || progressed ? from : from + OfficialNames.BATCH;
        sweepFrom = next < roles.size() ? roles.get(next).premiumId() : "";
    }

    private void sweepBatch(List<PremiumRole> batch) {
        var owners = official.ownersOf(batch.stream().map(PremiumRole::name)
                .filter(name -> name.matches("[A-Za-z0-9_]{1,16}")).distinct().toList());
        var current = batch.stream().filter(role -> new OfficialNames.Owner(role.premiumId(), role.name())
                .equals(owners.get(role.name().toLowerCase(Locale.ROOT)))).toList();
        synchronized (this) {
            // 查询官方期间可能已被改名或停用，只对齐到现在仍是这个名字的
            var unchanged = Set.copyOf(profiles.premiumRoles());
            align(current.stream().filter(unchanged::contains).toList());
        }
        current.forEach(role -> waiting.remove(role.premiumId()));
        batch.stream().filter(role -> !current.contains(role)).filter(this::worthAsking).forEach(role -> {
            pause(paceMillis);
            attempt(role);
        });
    }

    /** 已知改了名、只是还没进服，而且新名没有被人占着的，一天内不再查。 */
    private boolean worthAsking(PremiumRole role) {
        Seen seen = waiting.get(role.premiumId());
        return seen == null || clock.getAsLong() - seen.at() > 24 * 60 * MINUTE || heldByOther(seen.name(), role.uuid());
    }

    private boolean heldByOther(String name, String uuid) {
        return profiles.nameHolders(name).stream().anyMatch(holder -> !holder.uuid().equals(uuid));
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
        }
    }

    /** 代理通知或管理员手动刷新：不等玩家进服，直接改到官方当前名。没有生效中的正版角色时为空。 */
    public Optional<Map<String, Object>> refresh(String officialUuid) {
        if (!profiles.configured()) return Optional.empty();
        return profiles.premiumRole(officialUuid).map(role -> {
            Result result = settle(role, true);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("officialUuid", role.premiumId());
            body.put("name", result.name());
            body.put("officialName", result.officialName());
            body.put("renamed", !result.name().equals(role.mappedName()));
            body.put("conflict", result.conflict());
            return body;
        });
    }

    private record Result(String name, String officialName, String conflict) {}

    private synchronized Result settle(PremiumRole role, boolean force) {
        String now = currentName(role)
                .orElseThrow(() -> new IllegalStateException("官方档案中没有该正版账号"));
        if (!role.drifted() && now.equals(role.name())) {
            align(List.of(role));
            return new Result(role.name(), now, null);
        }
        if (!force && !role.drifted() && !heldByOther(now, role.uuid())) {
            waiting.put(role.premiumId(), new Seen(now, clock.getAsLong()));
            clearNotice(role.uuid());
            return new Result(role.name(), now, null);
        }
        // 占着新名的如果也是正版角色，把它的官方当前名一起查清，双方在同一个事务里改
        Map<String, String> names = new LinkedHashMap<>(Map.of(role.premiumId(), now));
        var wanted = new ArrayDeque<>(List.of(now));
        while (!wanted.isEmpty() && names.size() < MAX_CHAIN) {
            for (var holder : profiles.nameHolders(wanted.poll())) {
                if (holder.premiumId().isEmpty() || names.containsKey(holder.premiumId())) continue;
                currentName(profiles.premiumRole(holder.premiumId()).orElseGet(() -> new PremiumRole("", holder.uuid(),
                        holder.premiumId(), holder.name(), holder.name(), false))).ifPresent(name -> {
                    names.put(holder.premiumId(), name);
                    wanted.add(name);
                });
            }
        }
        if (names.values().stream().map(name -> name.toLowerCase(Locale.ROOT)).distinct().count() < names.size()) {
            throw new IllegalStateException("官方档案还在更新，同一个名字暂时对应两个账号");
        }
        if (!role.drifted() && skinHeldByOther(now, names.keySet())) {
            notice(role, now, "你的正版名已改为「" + now + "」，但皮肤站里这个名字已是其他玩家的角色，官网暂时仍按「" + role.name()
                    + "」显示，角色和存档都还在。请联系管理员处理。");
            return new Result(role.name(), now, "正版新角色名「" + now + "」已被其他玩家的皮肤站角色占用，暂不改名");
        }
        var follow = profiles.followOfficialNames(names);
        for (PremiumRole blocked : follow.blocked()) {
            String wantedName = names.get(blocked.premiumId());
            warn("正版改名被占用 uuid=" + blocked.uuid() + " " + blocked.name() + " -> " + wantedName, null);
            notice(blocked, wantedName, wantedName.equals(blocked.name())
                    ? "你的游戏 ID「" + wantedName + "」在官网登记的名字没能更新：这个名字已登记给其他玩家。进服不受影响，请联系管理员处理。"
                    : "你的正版名已改为「" + wantedName + "」，但这个游戏 ID 已被其他玩家使用，官网仍按「" + blocked.name()
                    + "」显示，角色和存档都还在。用新名字暂时进不了服，请联系管理员处理。");
        }
        align(follow.settled());
        follow.settled().forEach(settled -> System.getLogger("registration-provision").log(System.Logger.Level.INFO,
                "Premium name follows Mojang owner={0} uuid={1} name={2}", settled.owner(), settled.uuid(), settled.name()));
        var blocked = follow.blocked().stream().filter(item -> item.uuid().equals(role.uuid())).findFirst();
        return blocked.isPresent()
                ? new Result(role.name(), now, "正版新角色名「" + now + "」已被其他玩家的角色占用，暂不改名")
                : new Result(follow.settled().stream().filter(item -> item.uuid().equals(role.uuid())).findFirst()
                        .map(PremiumRole::name).orElse(role.name()), now, null);
    }

    /**
     * 官方当前名。按 UUID 查到的名字可能是官方的旧缓存，而登录库里的名字刚由代理按正版验证写入：
     * 两者不同时再按名字反查一次，登录库里的名字确实属于这个 UUID 就以它为准，免得改回旧名。
     */
    private Optional<String> currentName(PremiumRole role) {
        String loginName = role.name();
        Optional<String> now = official.nameOf(role.premiumId());
        if (now.isEmpty() || loginName == null || now.get().equals(loginName) || !loginName.matches("[A-Za-z0-9_]{1,16}")) return now;
        var owner = official.ownersOf(List.of(loginName)).get(loginName.toLowerCase(Locale.ROOT));
        if (owner != null && owner.uuid().equals(role.premiumId())) return Optional.of(owner.name());
        if (owner == null && role.drifted() && now.get().equals(role.mappedName())) {
            throw new IllegalStateException("官方档案还没更新到新名字「" + loginName + "」");
        }
        return now;
    }

    /** 主动改名会先占用登录名，皮肤站里别人的同名角色就再也开不了，所以先看一眼；玩家已用新名进服的不受此限。 */
    private boolean skinHeldByOther(String name, Set<String> premiumIds) {
        var holder = context.service("yudream-skin", PluginSkinService.class)
                .orElseThrow(() -> new IllegalStateException("皮肤服务暂不可用")).findProfileByName(name);
        if (holder.isEmpty()) return false;
        String uuid = holder.get().uuid().replace("-", "").toLowerCase(Locale.ROOT);
        return premiumIds.stream().map(profiles::premiumRole).flatMap(Optional::stream).noneMatch(moving -> moving.uuid().equals(uuid));
    }

    /** 登录库之外的各处跟上（每处都可重复执行，失败只记日志，下一轮巡检再补）。roles 的名字须已向官方核对过。 */
    private void align(Collection<PremiumRole> roles) {
        if (roles.isEmpty()) return;
        Set<String> skinBlocked = null;
        try {
            Map<String, String> names = new LinkedHashMap<>();
            roles.forEach(role -> names.put(role.uuid(), role.name()));
            skinBlocked = context.service("yudream-skin", PluginSkinService.class)
                    .orElseThrow(() -> new IllegalStateException("皮肤服务暂不可用")).followOfficialNames(names);
        } catch (RuntimeException | LinkageError error) {
            warn("皮肤站角色名没有跟上正版改名", error);
        }
        for (PremiumRole role : roles) {
            try {
                if (role.primary()) primaryNames.follow(role.owner(), role.uuid(), role.name());
                if (skinBlocked != null) {
                    if (skinBlocked.contains(role.uuid())) {
                        notice(role, role.name(), "你的游戏 ID 已更新为「" + role.name() + "」，进服不受影响。皮肤站里这个名字已是另一个角色的，"
                                + "你的皮肤站角色暂时保留旧名，请联系管理员处理。");
                    } else {
                        clearNotice(role.uuid());
                    }
                }
            } catch (RuntimeException error) {
                warn("开通记录没有跟上正版改名 uuid=" + role.uuid(), error);
            }
            try {
                OfficialIdentityLinks.rename(context, role.owner(), role.premiumId(), role.name());
            } catch (RuntimeException | LinkageError error) {
                warn("正版身份显示名没有跟上改名 uuid=" + role.uuid(), error);
            }
        }
    }

    private void notice(PremiumRole role, String officialName, String message) {
        var saved = repository.findRenameNotice(role.uuid());
        if (saved.filter(doc -> message.equals(doc.get("message"))).isPresent()) return;
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", role.uuid());
        doc.put("owner", role.owner());
        doc.put("premiumId", role.premiumId());
        doc.put("name", role.name());
        doc.put("officialName", officialName);
        doc.put("message", message);
        doc.put("detectedAt", clock.getAsLong());
        repository.saveRenameNotice(role.uuid(), doc);
    }

    private void clearNotice(String uuid) {
        if (repository.findRenameNotice(uuid).isPresent()) repository.deleteRenameNotice(uuid);
    }

    /** 该角色目前的改名提示；名字后来又变过的旧提示不算。 */
    public Optional<String> noticeFor(String profileUuid, String name) {
        return repository.findRenameNotice(profileUuid.replace("-", "").toLowerCase(Locale.ROOT))
                .filter(doc -> name.equals(doc.get("name"))).map(doc -> String.valueOf(doc.get("message")));
    }

    private static void warn(String what, Throwable error) {
        System.getLogger("registration-provision").log(System.Logger.Level.WARNING, "{0}{1}", what, error == null ? "" : "：" + error);
    }
}

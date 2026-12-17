package online.yudream.base.plugin.skin.infrastructure.mineskin;

import online.yudream.base.plugin.skin.domain.aggregate.SkinTexture;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 皮肤库材质 → Mojang 签名 textures（经 MineSkin），按 PNG SHA-256 + 模型缓存在集合 game_textures，每张图只转换一次。
 *
 * <p>单线程队列：选用（角色换肤 / 游戏端查询）插队，上传与定时巡检排队尾；严格按 MineSkin 给出的下一次请求时间等待，
 * 429 时退回队首。失败按次数退避（2 分钟起、至多 6 小时），期间游戏端回落到下一条规则，不阻塞进服。
 */
public class GameTextureSigner {

    public static final String STATUS_READY = "ready";
    public static final String STATUS_FAILED = "failed";
    static final int LOW_PRIORITY_LIMIT = 5000;
    static final long POLL_INTERVAL_MS = 1500;
    static final long JOB_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(3);
    static final long MAX_BACKOFF_MS = TimeUnit.HOURS.toMillis(6);

    public record Signed(String value, String signature, String skinUrl) {
    }

    private final YuDreamSkinRepository repository;
    private final MineSkinClient client;
    private final Supplier<String> apiKey;
    private final LongSupplier clock;
    private final LinkedBlockingDeque<String> queue = new LinkedBlockingDeque<>();
    private final Set<String> queued = ConcurrentHashMap.newKeySet();
    private volatile long nextAllowedAt;
    private volatile boolean stopped;
    private volatile String lastError;
    private volatile Thread worker;

    public GameTextureSigner(YuDreamSkinRepository repository, MineSkinClient client, Supplier<String> apiKey,
                             LongSupplier clock) {
        this.repository = repository;
        this.client = client;
        this.apiKey = apiKey;
        this.clock = clock;
    }

    public synchronized void start() {
        if (worker != null) {
            return;
        }
        Thread thread = new Thread(this::run, "yudream-skin-mineskin");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    public void shutdown() {
        stopped = true;
        Thread thread = worker;
        if (thread != null) {
            thread.interrupt();
        }
    }

    public static String variant(String model) {
        return "slim".equalsIgnoreCase(model) ? "slim" : "classic";
    }

    static String key(String hash, String variant) {
        return hash.toLowerCase(java.util.Locale.ROOT) + "_" + variant;
    }

    static boolean validHash(String hash) {
        return hash != null && hash.matches("[0-9a-fA-F]{16,128}");
    }

    /** 已转换好的签名材质；没有时排进队首（失败退避中则不排），返回 empty，调用方回落。 */
    public Optional<Signed> signed(String hash, String model) {
        if (!validHash(hash)) {
            return Optional.empty();
        }
        String id = key(hash, variant(model));
        Optional<Map<String, Object>> doc = repository.findGameTexture(id);
        if (doc.isPresent() && STATUS_READY.equals(doc.get().get("status"))) {
            Object value = doc.get().get("value");
            Object signature = doc.get().get("signature");
            if (value instanceof String v && signature instanceof String s && !v.isBlank() && !s.isBlank()) {
                return Optional.of(new Signed(v, s, doc.get().get("skinUrl") instanceof String u ? u : null));
            }
        }
        enqueue(hash, model, true);
        return Optional.empty();
    }

    /** 状态：pending（排队/转换中）、ready、failed、none（无效材质）。 */
    public String state(String hash, String model) {
        if (!validHash(hash)) {
            return "none";
        }
        String id = key(hash, variant(model));
        if (queued.contains(id)) {
            return "pending";
        }
        return repository.findGameTexture(id).map(doc -> String.valueOf(doc.get("status"))).orElse("pending");
    }

    /** 最近一次失败的错误码（state=failed 时）。 */
    public Optional<String> failure(String hash, String model) {
        if (!validHash(hash)) {
            return Optional.empty();
        }
        return repository.findGameTexture(key(hash, variant(model)))
                .filter(doc -> STATUS_FAILED.equals(doc.get("status")))
                .map(doc -> String.valueOf(doc.get("error")));
    }

    /** 玩家手动重试：清掉退避时间并插队（已成功的不动）。 */
    public void retry(String hash, String model) {
        if (!validHash(hash)) {
            return;
        }
        String id = key(hash, variant(model));
        repository.findGameTexture(id).filter(doc -> STATUS_FAILED.equals(doc.get("status"))).ifPresent(doc -> {
            Map<String, Object> reset = new LinkedHashMap<>(doc);
            reset.remove("_id");
            reset.put("status", "retry");
            reset.put("nextAttemptAt", 0L);
            repository.saveGameTexture(id, reset);
        });
        enqueue(hash, model, true);
    }

    public void enqueue(String hash, String model, boolean priority) {
        if (stopped || !validHash(hash)) {
            return;
        }
        String id = key(hash, variant(model));
        if (!due(id)) {
            return;
        }
        if (!queued.add(id)) {
            if (priority && queue.remove(id)) {
                queue.offerFirst(id);
            }
            return;
        }
        if (priority) {
            queue.offerFirst(id);
        } else if (queue.size() < LOW_PRIORITY_LIMIT) {
            queue.offerLast(id);
        } else {
            queued.remove(id);
        }
    }

    /** 还需要转换：没有记录，或失败且退避已过。 */
    private boolean due(String id) {
        Optional<Map<String, Object>> doc = repository.findGameTexture(id);
        if (doc.isEmpty()) {
            return true;
        }
        if (STATUS_READY.equals(doc.get().get("status"))) {
            return false;
        }
        return number(doc.get().get("nextAttemptAt")) <= clock.getAsLong();
    }

    public Map<String, Object> status() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("queued", queue.size());
        view.put("apiKeyConfigured", hasKey());
        view.put("nextRequestAt", nextAllowedAt);
        view.put("lastError", lastError);
        return view;
    }

    private boolean hasKey() {
        try {
            String key = apiKey.get();
            return key != null && !key.isBlank();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void run() {
        while (!stopped) {
            String id;
            try {
                id = queue.take();
            } catch (InterruptedException interrupted) {
                return;
            }
            boolean requeue = false;
            try {
                requeue = process(id);
            } catch (InterruptedException interrupted) {
                return;
            } catch (RuntimeException unexpected) {
                lastError = unexpected.getClass().getSimpleName();
            } finally {
                if (requeue && !stopped) {
                    queue.offerFirst(id);
                } else {
                    queued.remove(id);
                }
            }
        }
    }

    /** 处理一项；返回 true 表示被限流，需要退回队首。 */
    boolean process(String id) throws InterruptedException {
        int split = id.lastIndexOf('_');
        String hash = id.substring(0, split);
        String variant = id.substring(split + 1);
        if (!due(id)) {
            return false;
        }
        Optional<SkinTexture> texture = repository.findTextureByHash(hash);
        if (texture.isEmpty() || !"skin".equalsIgnoreCase(texture.get().type())) {
            fail(id, hash, variant, "texture_missing");
            return false;
        }
        byte[] png;
        try (InputStream input = repository.readTextureFile(texture.get()).orElseThrow().inputStream()) {
            png = input.readAllBytes();
        } catch (Exception unreadable) {
            fail(id, hash, variant, "texture_unreadable");
            return false;
        }
        String key = keyOrNull();
        MineSkinClient.Outcome outcome;
        try {
            waitTurn();
            outcome = client.submit(png, variant, "yg-" + hash.substring(0, Math.min(12, hash.length())), key);
            note(outcome.nextRequestAt());
            long deadline = clock.getAsLong() + JOB_TIMEOUT_MS;
            while (outcome.state() == MineSkinClient.State.PENDING && clock.getAsLong() < deadline) {
                Thread.sleep(POLL_INTERVAL_MS);
                outcome = client.poll(outcome.jobId(), key);
                note(outcome.nextRequestAt());
            }
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception network) {
            nextAllowedAt = Math.max(nextAllowedAt, clock.getAsLong() + 10_000);
            fail(id, hash, variant, "network:" + network.getClass().getSimpleName());
            return false;
        }
        switch (outcome.state()) {
            case COMPLETED -> {
                Map<String, Object> doc = new LinkedHashMap<>();
                doc.put("hash", hash);
                doc.put("variant", variant);
                doc.put("status", STATUS_READY);
                doc.put("value", outcome.value());
                doc.put("signature", outcome.signature());
                doc.put("skinUrl", outcome.skinUrl());
                doc.put("mineskinUuid", outcome.mineskinUuid());
                doc.put("updatedAt", clock.getAsLong());
                repository.saveGameTexture(id, doc);
                lastError = null;
                return false;
            }
            case RATE_LIMITED -> {
                lastError = "rate_limited";
                return true;
            }
            case PENDING -> {
                fail(id, hash, variant, "job_timeout");
                return false;
            }
            default -> {
                fail(id, hash, variant, outcome.error());
                return false;
            }
        }
    }

    private String keyOrNull() {
        try {
            String key = apiKey.get();
            return key == null || key.isBlank() ? null : key;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void waitTurn() throws InterruptedException {
        long wait = nextAllowedAt - clock.getAsLong();
        if (wait > 0) {
            Thread.sleep(Math.min(wait, TimeUnit.MINUTES.toMillis(10)));
        }
    }

    private void note(long next) {
        if (next > nextAllowedAt) {
            nextAllowedAt = next;
        }
    }

    private void fail(String id, String hash, String variant, String error) {
        long now = clock.getAsLong();
        int attempts = repository.findGameTexture(id).map(doc -> (int) number(doc.get("attempts"))).orElse(0) + 1;
        long backoff = Math.min(MAX_BACKOFF_MS, TimeUnit.MINUTES.toMillis(2) << Math.min(attempts - 1, 10));
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("hash", hash);
        doc.put("variant", variant);
        doc.put("status", STATUS_FAILED);
        doc.put("error", error == null ? "failed" : error);
        doc.put("attempts", attempts);
        doc.put("updatedAt", now);
        doc.put("nextAttemptAt", now + backoff);
        repository.saveGameTexture(id, doc);
        lastError = error;
    }

    private static long number(Object raw) {
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return raw == null ? 0 : Long.parseLong(String.valueOf(raw));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}

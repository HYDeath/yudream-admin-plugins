package online.yudream.base.plugin.polls.infrastructure;

import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * ID 生成器：13 位补零的倒置毫秒时间戳 + 8 位 hex 后缀。
 *
 * <p>宿主文档存储按 _id 字典序升序返回，倒置后字典序即「最新在前」；
 * 同毫秒内递减后缀保证同一毫秒内的先后次序稳定。</p>
 */
public final class Ids {
    private static final long MAX_MILLIS = 9_999_999_999_999L;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final AtomicLong STATE = new AtomicLong(0);

    private Ids() {
    }

    public static synchronized String newId() {
        long inverted = MAX_MILLIS - System.currentTimeMillis();
        if (inverted != STATE.get() >>> 32) {
            STATE.set((inverted << 32) | (4096 + RANDOM.nextInt(Integer.MAX_VALUE - 4096)));
        }
        long suffix = STATE.updateAndGet(state -> state - 1);
        return String.format("%013d-%08x", inverted, (int) suffix);
    }
}

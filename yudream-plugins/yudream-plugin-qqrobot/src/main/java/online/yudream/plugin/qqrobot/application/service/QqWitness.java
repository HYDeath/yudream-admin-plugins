package online.yudream.plugin.qqrobot.application.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 旧机器人旁证：官方机器人只给 member_openid，同群的 NapCat 看得到 QQ 号。服务器上的 onebotd 把群里 @ 官方机器人的消息记成
 * 「时间 QQ号 文字指纹」，写进宿主配置目录，只留最近一分钟，不含原文。直接发的指令也记，触发词由 {@link #share} 给它。
 *
 * <p>两边时间相差不超过 1 秒、文字相同，并且前后 10 秒内只有一个 QQ、一个群成员说过这句话，才认为是同一个人；
 * 只要有第二个人说过同样的话就放弃，宁可认不出，也不认错。</p>
 */
public final class QqWitness {
    /** 收到消息后至少等这么久再判断，让两边都收齐。 */
    static final long SETTLE = 1_500, WAIT = 2_500, STEP = 250;
    static final long NEAR_SECONDS = 1, CROWD_SECONDS = 10;

    private record Line(long at, String qq, String print) { }
    private record Asked(long at, String member, String print) { }

    private final Supplier<String> file;
    private Path triggers;
    private String shared = "";
    private final Deque<Asked> asked = new ArrayDeque<>();

    public QqWitness(Path path) {
        this(() -> {
            try {
                return Files.exists(path) ? Files.readString(path) : "";
            } catch (IOException error) {
                return "";
            }
        });
        triggers = path.resolveSibling("qq-triggers.txt");
    }

    /** 把指令触发词写给旁证程序；内容没变就不写，写不进去也不影响机器人。 */
    synchronized void share(java.util.Collection<String> words) {
        String text = words.stream().map(QqWitness::plain).filter(word -> !word.isEmpty()).distinct().sorted()
                .collect(java.util.stream.Collectors.joining("\n"));
        if (triggers == null || text.isEmpty() || text.equals(shared)) return;
        try {
            Path next = triggers.resolveSibling(triggers.getFileName() + ".tmp");
            Files.writeString(next, text + "\n");
            Files.move(next, triggers, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            shared = text;
        } catch (IOException error) {
            System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "指令触发词没有写出: {0}", error.getClass().getSimpleName());
        }
    }

    QqWitness(Supplier<String> file) {
        this.file = file;
    }

    /**
     * 等两边都收齐后再查，最多等到收到消息后 {@link #WAIT} 毫秒。
     * 用计时器从收到消息时算起，不能拿本机时间减消息时间：服务器时钟慢 30 秒时会多等 30 秒，机器人早已回复「没认出」。
     */
    public Optional<String> await(String groupNumber, String member, String content, boolean mentioned, long sentAt) {
        String print = fingerprint(content, mentioned);
        remember(member, print, sentAt);
        long received = System.nanoTime();
        while (true) {
            long age = (System.nanoTime() - received) / 1_000_000;
            if (age >= SETTLE) {
                var found = find(groupNumber, member, print, sentAt);
                if (found.isPresent() || age >= WAIT) return found;
            }
            try {
                Thread.sleep(STEP);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        }
    }

    synchronized void remember(String member, String print, long sentAt) {
        asked.addLast(new Asked(sentAt / 1000, member, print));
        while (asked.size() > 500) asked.removeFirst();
    }

    synchronized Optional<String> find(String groupNumber, String member, String print, long sentAt) {
        long at = sentAt / 1000, since = Long.MAX_VALUE;
        if (print.isEmpty() || groupNumber == null || groupNumber.isBlank()) return Optional.empty();
        if (asked.stream().anyMatch(other -> other.print().equals(print) && !other.member().equals(member)
                && Math.abs(other.at() - at) <= CROWD_SECONDS)) return Optional.empty();
        String group = "";
        List<Line> lines = new ArrayList<>();
        for (String row : file.get().split("\n")) {
            String[] part = row.trim().split(" ");
            try {
                if (part.length == 2 && "group".equals(part[0])) group = part[1];
                else if (part.length == 2 && "since".equals(part[0])) since = Long.parseLong(part[1]);
                else if (part.length == 3) lines.add(new Line(Long.parseLong(part[0]), part[1], part[2]));
            } catch (NumberFormatException ignored) {
                // 坏行跳过
            }
        }
        // 刚连上时可能漏看了前面的消息，不能判断有没有第二个人
        if (!groupNumber.trim().equals(group) || since > at - CROWD_SECONDS) return Optional.empty();
        var people = new HashSet<String>();
        boolean near = false;
        for (Line line : lines) {
            if (!line.print().equals(print) || Math.abs(line.at() - at) > CROWD_SECONDS) continue;
            people.add(line.qq());
            near |= Math.abs(line.at() - at) <= NEAR_SECONDS;
        }
        return near && people.size() == 1 ? Optional.of(people.iterator().next()) : Optional.empty();
    }

    /**
     * 只留文字和数字再取指纹：两边对 @、表情、空格和标点的写法不同。与 onebotd.py 保持一致。
     * 只 @ 机器人、没写字的也算一句话（用 @ 代替，正文里不会留下这个符号）；没 @ 又没有文字时为空，不参与核对。
     */
    static String fingerprint(String content, boolean mentioned) {
        String kept = plain(content);
        if (kept.isEmpty() && mentioned) kept = "@";
        if (kept.isEmpty()) return "";
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(kept.getBytes(StandardCharsets.UTF_8))).substring(0, 32);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String plain(String content) {
        if (content == null) return "";
        var kept = new StringBuilder();
        Normalizer.normalize(content, Normalizer.Form.NFKC).replaceAll("<[^<>]{1,300}>", " ")
                .codePoints().filter(Character::isLetterOrDigit).forEach(kept::appendCodePoint);
        return kept.toString();
    }
}

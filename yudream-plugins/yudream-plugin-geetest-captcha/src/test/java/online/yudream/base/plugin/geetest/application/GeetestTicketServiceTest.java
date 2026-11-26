package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.geetest.domain.GeetestTicket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 票据只能用一次：含并发抢占与过期清理。 */
class GeetestTicketServiceTest {

    private static final String USERNAME = "alice";
    private static final String EMAIL = "alice@example.com";

    private MemoryDocumentStore documents;
    private GeetestTicketService tickets;
    private String subjectKey;

    @BeforeEach
    void setUp() {
        documents = new MemoryDocumentStore();
        tickets = new GeetestTicketService(documents);
        subjectKey = GeetestTicket.subjectKey(USERNAME, EMAIL);
    }

    @Test
    void firstConsumeSucceedsSecondFails() {
        tickets.issue(subjectKey, GeetestTicket.MODE_ONLINE, "127.0.0.1", "junit", 300, "verified");

        assertTrue(tickets.consume(subjectKey).success());
        GeetestTicketService.ConsumeResult second = tickets.consume(subjectKey);
        assertFalse(second.success());
        assertEquals("consumed", second.reason());
    }

    @Test
    void consumeWithoutTicketReportsMissing() {
        GeetestTicketService.ConsumeResult result = tickets.consume(subjectKey);
        assertFalse(result.success());
        assertEquals("missing", result.reason());
    }

    @Test
    void expiredTicketIsRejectedAndPurged() {
        tickets.issue(subjectKey, GeetestTicket.MODE_ONLINE, "127.0.0.1", "junit", 30, "verified");
        // 手工把过期时间拨到过去
        documents.findById(GeetestTicketService.COLLECTION, subjectKey).ifPresent(doc -> {
            doc.put("expiresAtMillis", System.currentTimeMillis() - 1_000);
            documents.save(GeetestTicketService.COLLECTION, subjectKey, doc);
        });

        GeetestTicketService.ConsumeResult result = tickets.consume(subjectKey);
        assertFalse(result.success());
        assertEquals("expired", result.reason());
        assertTrue(tickets.find(subjectKey).isEmpty(), "过期票据应被清理");
    }

    @Test
    void concurrentConsumeOnlyOneWins() throws Exception {
        tickets.issue(subjectKey, GeetestTicket.MODE_ONLINE, "127.0.0.1", "junit", 300, "verified");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Boolean> task = () -> {
            start.await();
            return tickets.consume(subjectKey).success();
        };
        java.util.List<Future<Boolean>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(task));
        }
        start.countDown();
        int wins = 0;
        for (Future<Boolean> future : futures) {
            if (future.get(10, TimeUnit.SECONDS)) {
                wins++;
            }
        }
        pool.shutdownNow();

        assertEquals(1, wins, "并发下只能有一个消费成功");
    }

    @Test
    void subjectKeyIsNormalizedAndNotPlaintext() {
        String upper = GeetestTicket.subjectKey(" Alice ", "ALICE@Example.com");
        assertEquals(subjectKey, upper);
        assertFalse(upper.contains("alice"));
        assertFalse(upper.contains("example"));
        assertEquals(64, upper.length());
    }

    @Test
    void differentSubjectsDoNotShareTickets() {
        tickets.issue(subjectKey, GeetestTicket.MODE_OFFLINE, "127.0.0.1", "junit", 300, "verified");
        String other = GeetestTicket.subjectKey("bob", "bob@example.com");
        assertFalse(tickets.consume(other).success());
        Optional<GeetestTicket> mine = tickets.find(subjectKey);
        assertTrue(mine.isPresent());
        assertEquals(GeetestTicket.MODE_OFFLINE, mine.get().mode());
    }
}

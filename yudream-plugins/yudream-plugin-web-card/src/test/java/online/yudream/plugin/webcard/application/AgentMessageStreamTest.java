package online.yudream.plugin.webcard.application;

import online.yudream.base.plugin.spi.http.PluginSseStream;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AgentMessageStreamTest {
    @Test
    void cancellationStopsThePendingAiCall() throws Exception {
        CountDownLatch waiting = new CountDownLatch(1);
        CompletableFuture<String> call = new CompletableFuture<>() {
            @Override public String join() { waiting.countDown(); return super.join(); }
        };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            AgentMessageStream stream = new AgentMessageStream("stream", "session", value -> {
                value.await(call);
                fail("a cancelled AI call must not continue");
            }, executor);
            RecordingSubscriber subscriber = new RecordingSubscriber();
            stream.subscribe(subscriber);
            assertTrue(waiting.await(2, TimeUnit.SECONDS));
            stream.cancel();
            assertTrue(subscriber.completed.await(2, TimeUnit.SECONDS));
            assertTrue(call.isCancelled());
            assertEquals(List.of("message.cancelled"), subscriber.names);
        }
    }

    @Test
    void cancellationCompletesSubscribersAndPreventsFurtherWrites() throws Exception {
        AgentMessageStream stream = new AgentMessageStream("stream", "session", value -> {
            value.start();
            value.cancel();
            assertThrows(java.util.concurrent.CancellationException.class, () -> value.whileActive(() -> fail("must not write a proposal")));
            value.delta("ignored");
        });
        RecordingSubscriber subscriber = new RecordingSubscriber();
        stream.subscribe(subscriber);
        assertTrue(subscriber.completed.await(2, TimeUnit.SECONDS));
        assertEquals(List.of("message.start", "message.cancelled"), subscriber.names);
    }

    @Test
    void cancelledStreamDoesNotStartForALateSubscriber() throws Exception {
        AgentMessageStream stream = new AgentMessageStream("stream", "session", value -> fail("must not start"));
        stream.cancel();
        RecordingSubscriber subscriber = new RecordingSubscriber();
        stream.subscribe(subscriber);
        assertTrue(subscriber.completed.await(2, TimeUnit.SECONDS));
        assertEquals(List.of("message.cancelled"), subscriber.names);
    }

    @Test
    void startsOnFirstSubscriberAndReplaysEventsToLateSubscriber() throws Exception {
        AgentMessageStream stream = new AgentMessageStream("stream-1", "session-1", value -> {
            value.start();
            value.delta("hello");
            value.completeMessage("hello");
            value.warning("bad plan");
            value.complete();
        });
        RecordingSubscriber first = new RecordingSubscriber();
        stream.subscribe(first);
        assertTrue(first.completed.await(2, TimeUnit.SECONDS));

        RecordingSubscriber late = new RecordingSubscriber();
        stream.subscribe(late);
        assertTrue(late.completed.await(2, TimeUnit.SECONDS));
        assertEquals(List.of("message.start", "message.delta", "message.complete", "proposal.warning"), late.names);
        assertEquals("hello", ((Map<?, ?>) late.payloads.get(1)).get("delta"));
    }

    private static final class RecordingSubscriber implements PluginSseStream.Subscriber {
        private final List<String> names = new ArrayList<>();
        private final List<Object> payloads = new ArrayList<>();
        private final CountDownLatch completed = new CountDownLatch(1);
        @Override public void send(String event, Object payload) { names.add(event); payloads.add(payload); }
        @Override public void complete() { completed.countDown(); }
        @Override public void error(Throwable error) { fail(error); }
    }
}

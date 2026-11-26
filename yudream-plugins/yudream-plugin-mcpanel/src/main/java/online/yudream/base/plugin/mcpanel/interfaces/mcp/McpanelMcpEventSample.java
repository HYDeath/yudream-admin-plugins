package online.yudream.base.plugin.mcpanel.interfaces.mcp;

import online.yudream.base.plugin.mcpanel.infrastructure.support.McpanelJson;
import online.yudream.base.plugin.spi.http.PluginSseStream;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 将 SSE 转为有限事件样本；调用结束、失败或中断时均解除订阅，不持有跨调用会话。 */
final class McpanelMcpEventSample implements AutoCloseable, PluginSseStream.Subscriber {
    private static final int MAX_BYTES = 256 * 1024;
    private final PluginSseStream stream;
    private final int maxEvents;
    private final long sampleMs;
    private final List<Map<String, Object>> events = new ArrayList<>();
    private int bytes;
    private boolean ended;
    private boolean truncated;
    private String failure;

    McpanelMcpEventSample(PluginSseStream stream, Map<String, Object> args) {
        this.stream = stream;
        maxEvents = ((Number) args.getOrDefault("maxEvents", 50)).intValue();
        sampleMs = ((Number) args.getOrDefault("sampleMs", 1000)).longValue();
        try {
            stream.subscribe(this);
        } catch (RuntimeException error) {
            stream.unsubscribe(this);
            throw error;
        }
    }

    @Override
    public synchronized void send(String event, Object data) {
        if (ended) return;
        var node = McpanelJson.mapper().valueToTree(data);
        Map<String, Object> frame = Map.of("event", event == null ? "message" : event, "data", node);
        try {
            int length = McpanelJson.mapper().writeValueAsBytes(frame).length;
            if (bytes + length > MAX_BYTES) {
                ended = true;
                truncated = true;
            } else {
                bytes += length;
                events.add(frame);
                if (events.size() == maxEvents) {
                    ended = true;
                    truncated = true;
                }
            }
        } catch (java.io.IOException error) {
            failure = "事件无法序列化";
            ended = true;
        }
        if (ended) notifyAll();
    }

    @Override
    public synchronized void complete() {
        ended = true;
        notifyAll();
    }

    @Override
    public synchronized void error(Throwable error) {
        failure = error.getMessage() == null ? "事件流已断开" : error.getMessage();
        ended = true;
        notifyAll();
    }

    synchronized Map<String, Object> await() {
        long deadline = System.nanoTime() + sampleMs * 1_000_000L;
        while (!ended) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            try {
                java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this, remaining);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                failure = "事件采样被中断；已下发的操作不会自动重试";
                break;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("events", List.copyOf(events));
        result.put("truncated", truncated);
        result.put("completed", ended && !truncated && failure == null);
        if (failure != null) result.put("streamError", failure);
        return result;
    }

    @Override
    public void close() {
        synchronized (this) { ended = true; }
        stream.unsubscribe(this);
    }
}

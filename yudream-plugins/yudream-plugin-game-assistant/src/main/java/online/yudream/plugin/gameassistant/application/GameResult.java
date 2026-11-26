package online.yudream.plugin.gameassistant.application;

import java.util.Map;

public record GameResult(String text, Map<String, Object> data) {
    public GameResult { data = Map.copyOf(data); }
}

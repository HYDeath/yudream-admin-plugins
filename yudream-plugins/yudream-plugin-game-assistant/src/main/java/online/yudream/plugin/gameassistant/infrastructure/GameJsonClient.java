package online.yudream.plugin.gameassistant.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;

@FunctionalInterface
public interface GameJsonClient {
    JsonNode get(URI uri);
}

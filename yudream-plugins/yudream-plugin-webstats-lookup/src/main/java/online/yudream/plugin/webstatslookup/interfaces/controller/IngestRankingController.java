package online.yudream.plugin.webstatslookup.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.webstatslookup.application.RankingIngestService;
import online.yudream.plugin.webstatslookup.bootstrap.WebstatsLookupPlugin;

/**
 * Ingest endpoint for the game-side YG-WebStats plugin.
 *
 * <p>It is gated by a dedicated permission so a host API key (not a user session) can hold it.
 * The old server compared a shared secret in {@code X-Ranking-Token}; that secret no longer
 * exists here, so the credential is the host-issued API key bound to this permission.</p>
 */
public final class IngestRankingController {
    private final RankingIngestService service;

    public IngestRankingController(RankingIngestService service) {
        this.service = service;
    }

    @PluginHttpEndpoint(method = "POST", path = "/ingest/rankings", permission = WebstatsLookupPlugin.INGEST)
    public PluginHttpResponse ingest(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.ingest(request.body())));
    }
}

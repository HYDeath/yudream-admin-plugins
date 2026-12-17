package online.yudream.base.plugin.minecraft.application.dto;

import java.util.List;

public record MinecraftServerDTO(
        String id,
        String name,
        String descriptionMarkdown,
        boolean enabled,
        int sort,
        List<EndpointDTO> endpoints,
        List<SeasonDTO> seasons,
        SeasonDTO currentSeason,
        MinecraftServerStatusDTO status,
        MinecraftServerMapDTO map,
        TopologyDTO topology,
        long createdAt,
        long updatedAt,
        boolean testServer
) {

    public MinecraftServerDTO(String id, String name, String descriptionMarkdown, boolean enabled, int sort,
                              List<EndpointDTO> endpoints, List<SeasonDTO> seasons, SeasonDTO currentSeason,
                              MinecraftServerStatusDTO status, MinecraftServerMapDTO map, TopologyDTO topology,
                              long createdAt, long updatedAt) {
        this(id, name, descriptionMarkdown, enabled, sort, endpoints, seasons, currentSeason, status, map, topology,
                createdAt, updatedAt, false);
    }

    /**
     * 对外视图：只保留公开线路（及其状态）。官网 / 公共服务器列表、QQ 机器人、主题区块与启动器数据卡片
     * 都用它，非公开的备用线路不会出现在这些地方；完整线路只经 YMCL MIP 下发给审核通过的玩家。
     */
    public MinecraftServerDTO publicLinesOnly() {
        if (endpoints == null || endpoints.stream().allMatch(EndpointDTO::publicLine)) {
            return this;
        }
        List<EndpointDTO> visible = endpoints.stream().filter(EndpointDTO::publicLine).toList();
        java.util.Set<String> ids = visible.stream().map(EndpointDTO::id).collect(java.util.stream.Collectors.toSet());
        MinecraftServerStatusDTO filteredStatus = status == null || status.endpoints() == null ? status
                : new MinecraftServerStatusDTO(status.serverId(), status.status(), status.onlinePlayers(), status.maxPlayers(),
                status.endpoints().stream().filter(item -> ids.contains(item.endpointId())).toList(), status.checkedAt());
        return new MinecraftServerDTO(id, name, descriptionMarkdown, enabled, sort, visible, seasons, currentSeason,
                filteredStatus, map, topology, createdAt, updatedAt, testServer);
    }

    /**
     * The proxy's reported downstream-server list. Absent for a server that is not a proxy, or a
     * proxy whose bridge has not reported yet.
     */
    public record TopologyDTO(
            String proxy,
            String proxyVersion,
            long reportedAt,
            List<SubServerDTO> servers
    ) {

        public boolean reported() {
            return reportedAt > 0;
        }
    }

    public record SubServerDTO(
            String name,
            String address,
            int online,
            boolean sensor,
            boolean defaultServer,
            int sort
    ) {
    }

    public record EndpointDTO(
            String id,
            String name,
            String host,
            int port,
            String edition,
            boolean primaryLine,
            boolean enabled,
            int sort,
            boolean publicLine
    ) {

        public EndpointDTO(String id, String name, String host, int port, String edition, boolean primaryLine,
                           boolean enabled, int sort) {
            this(id, name, host, port, edition, primaryLine, enabled, sort, true);
        }

        /**
         * 下发/展示地址。自动端口线路（{@code port <= 0}，Java 版由客户端自行 SRV 解析）
         * 与 Java 默认端口 25565 一律只输出 host，拼接 {@code :0} 会导致客户端无法连接。
         */
        public String address() {
            return port <= 0 || port == 25565 ? host : host + ":" + port;
        }
    }

    public record SeasonDTO(
            String id,
            String name,
            String description,
            Long startedAt,
            Long endedAt,
            boolean current,
            int sort,
            ModpackBindingDTO modpackBinding
    ) {
    }
}

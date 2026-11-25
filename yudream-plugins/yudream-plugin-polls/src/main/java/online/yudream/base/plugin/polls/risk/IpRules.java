package online.yudream.base.plugin.polls.risk;

/** IP 规则匹配：支持单个 IPv4/IPv6 地址与 CIDR（IPv4）。 */
final class IpRules {
    private IpRules() {
    }

    static boolean matches(String rule, String ip) {
        if (rule == null || ip == null) {
            return false;
        }
        String pattern = rule.trim();
        String value = ip.trim();
        if (pattern.isEmpty() || value.isEmpty()) {
            return false;
        }
        if (!pattern.contains("/")) {
            return pattern.equalsIgnoreCase(value);
        }
        String[] parts = pattern.split("/", 2);
        int prefix;
        try {
            prefix = Integer.parseInt(parts[1]);
        }
        catch (NumberFormatException e) {
            return false;
        }
        byte[] network = parseIpv4(parts[0]);
        byte[] candidate = parseIpv4(value);
        if (network == null || candidate == null || prefix < 0 || prefix > 32) {
            return false;
        }
        int fullBytes = prefix / 8;
        int remainder = prefix % 8;
        for (int i = 0; i < fullBytes; i++) {
            if (network[i] != candidate[i]) {
                return false;
            }
        }
        if (remainder == 0) {
            return true;
        }
        int mask = 0xFF << (8 - remainder);
        return (network[fullBytes] & mask) == (candidate[fullBytes] & mask);
    }

    private static byte[] parseIpv4(String text) {
        String[] segments = text.split("\\.");
        if (segments.length != 4) {
            return null;
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            try {
                int value = Integer.parseInt(segments[i]);
                if (value < 0 || value > 255) {
                    return null;
                }
                bytes[i] = (byte) value;
            }
            catch (NumberFormatException e) {
                return null;
            }
        }
        return bytes;
    }
}

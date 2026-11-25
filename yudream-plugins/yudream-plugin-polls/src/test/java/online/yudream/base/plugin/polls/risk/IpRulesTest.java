package online.yudream.base.plugin.polls.risk;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class IpRulesTest {

    @Test
    void matchesExactIp() {
        assertTrue(IpRules.matches("1.2.3.4", "1.2.3.4"));
        assertFalse(IpRules.matches("1.2.3.4", "1.2.3.5"));
    }

    @Test
    void matchesCidr() {
        assertTrue(IpRules.matches("10.0.0.0/8", "10.255.1.2"));
        assertFalse(IpRules.matches("10.0.0.0/8", "11.0.0.1"));
        assertTrue(IpRules.matches("192.168.1.0/24", "192.168.1.77"));
        assertFalse(IpRules.matches("192.168.1.0/24", "192.168.2.77"));
        assertTrue(IpRules.matches("203.0.113.0/25", "203.0.113.1"));
        assertFalse(IpRules.matches("203.0.113.0/25", "203.0.113.200"));
    }

    @Test
    void ignoresMalformedRules() {
        assertFalse(IpRules.matches("not-an-ip", "1.2.3.4"));
        assertFalse(IpRules.matches("10.0.0.0/99", "10.0.0.1"));
        assertFalse(IpRules.matches("", "1.2.3.4"));
    }
}

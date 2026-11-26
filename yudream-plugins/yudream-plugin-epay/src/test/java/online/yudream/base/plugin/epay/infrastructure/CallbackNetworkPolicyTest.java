package online.yudream.base.plugin.epay.infrastructure;

import online.yudream.base.plugin.epay.application.EpayCallbackAddressException;
import online.yudream.base.plugin.epay.domain.CallbackPolicy;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CallbackNetworkPolicyTest {
    @Test
    void privateResolutionRequiresTheExactMerchantAddress() throws Exception {
        InetAddress[] privateRoute = { InetAddress.getByName("192.168.10.20") };
        assertThrows(EpayCallbackAddressException.class, () -> PublicCallbackClient.validateAddresses(privateRoute, List.of()));
        assertThrows(EpayCallbackAddressException.class, () -> PublicCallbackClient.validateAddresses(privateRoute, List.of("192.168.10.21")));
        assertSame(privateRoute, PublicCallbackClient.validateAddresses(privateRoute, CallbackPolicy.privateAddresses(List.of("192.168.10.20"))));
        // The old connection policy cannot be reused after revocation or a DNS change.
        assertThrows(EpayCallbackAddressException.class, () -> PublicCallbackClient.validateAddresses(privateRoute, List.of()));
        InetAddress[] changed = { InetAddress.getByName("192.168.10.21") };
        assertThrows(EpayCallbackAddressException.class, () -> PublicCallbackClient.validateAddresses(changed, List.of("192.168.10.20")));
    }

    @Test
    void trustCannotIncludeMetadataLoopbackNamesOrRanges() {
        for (String value : List.of("127.0.0.1", "::1", "169.254.169.254", "fe80::1", "100.64.0.1", "0.0.0.0", "8.8.8.8", "merchant.example", "192.168.10.0/24", "192.168.10.999", "fc00::1%eth0")) {
            assertThrows(IllegalArgumentException.class, () -> CallbackPolicy.privateAddresses(List.of(value)), value);
        }
        assertTrue(CallbackPolicy.privateAddresses(null).isEmpty());
        assertEquals(List.of("10.20.30.40", "fc00:0:0:0:0:0:0:1"), CallbackPolicy.privateAddresses(List.of("10.20.30.40", "fc00::1")));
    }

    @Test
    void everyDnsAnswerIsValidatedBeforeConnecting() throws Exception {
        InetAddress[] mixed = { InetAddress.getByName("8.8.8.8"), InetAddress.getByName("127.0.0.1") };
        assertThrows(EpayCallbackAddressException.class, () -> PublicCallbackClient.validateAddresses(mixed, List.of()));
        InetAddress[] publicRoute = { InetAddress.getByName("8.8.8.8") };
        assertSame(publicRoute, PublicCallbackClient.validateAddresses(publicRoute, List.of()));
    }
}

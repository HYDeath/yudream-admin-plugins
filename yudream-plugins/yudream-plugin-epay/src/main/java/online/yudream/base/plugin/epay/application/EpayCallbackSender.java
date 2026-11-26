package online.yudream.base.plugin.epay.application;

import java.net.URI;
import java.util.List;

@FunctionalInterface
public interface EpayCallbackSender {
    boolean send(URI target, List<String> privateCallbackAddresses) throws Exception;
}

package online.yudream.base.plugin.epay.application;

import java.io.IOException;

/** A diagnostic safe to show administrators, without callback signatures or response bodies. */
public final class EpayCallbackException extends IOException {
    public EpayCallbackException(String message) { super(message); }
}

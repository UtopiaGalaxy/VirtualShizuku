package dev.injectadb.virtualshizuku.router;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;

import java.util.HashMap;
import java.util.Map;

/**
 * Step 6: transactRemote (ShizukuBinderWrapper) routing.
 *
 * A wrapped system-service binder call arrives with the target descriptor
 * and transaction code. The router dispatches by descriptor to a handler
 * that speaks to the container's virtual service (or a policy-filtered
 * proxy). Unknown descriptors are denied and audited, never forwarded to
 * the real system service: forwarding would present the host app's
 * identity to the system and bypass container virtualization.
 */
public final class RemoteTransactRouter {

    /** Handles one descriptor. Return false if the code is not handled. */
    public interface Handler {
        boolean transact(String requestingPackage, int code, Object data, Object reply, int flags)
                throws Exception;

        /**
         * Target-aware variant used by handlers that need to inspect/reuse
         * the original wrapped binder. Defaults to the legacy descriptor-only
         * method so existing handlers and lambdas stay source compatible.
         */
        default boolean transact(String requestingPackage, Object target, int code,
                                 Object data, Object reply, int flags) throws Exception {
            return transact(requestingPackage, code, data, reply, flags);
        }

        /**
         * Optional per-transaction capability. Returning null falls back to
         * the capability registered for the descriptor.
         */
        default Capability capability(String requestingPackage, Object target,
                                      int code, Object data) {
            return null;
        }
    }

    public enum Outcome { HANDLED, DENIED_BY_POLICY, NO_HANDLER, NOT_HANDLED, ERROR }

    private final Map<String, Handler> handlers = new HashMap<>();
    private final Map<String, Capability> capabilities = new HashMap<>();
    private final PolicyEngine policy;

    public RemoteTransactRouter(PolicyEngine policy) {
        this.policy = policy;
    }

    public void register(String descriptor, Capability capability, Handler handler) {
        handlers.put(descriptor, handler);
        capabilities.put(descriptor, capability);
    }

    public boolean hasHandler(String descriptor) {
        return handlers.containsKey(descriptor);
    }

    public Outcome route(String requestingPackage, String descriptor, int code,
                         Object data, Object reply, int flags) {
        return route(requestingPackage, null, descriptor, code, data, reply, flags);
    }

    /**
     * Route a wrapped transaction while passing the original target binder
     * through as an opaque object. The pure-Java router never dereferences
     * it; Android handlers use it to reach an explicit container proxy.
     */
    public Outcome route(String requestingPackage, Object target, String descriptor,
                         int code, Object data, Object reply, int flags) {
        Handler handler = handlers.get(descriptor);
        Capability cap = null;
        if (handler != null) {
            try {
                cap = handler.capability(requestingPackage, target, code, data);
            } catch (Exception ignored) {
                // A failing capability resolver must fall back to descriptor
                // policy rather than skipping the check.
            }
        }
        if (cap == null) {
            cap = dev.injectadb.api.Compat.getOrDefault(capabilities, descriptor,
                    Capability.SHELL_COMMANDS);
        }
        PolicyEngine.Decision decision = policy.check(requestingPackage, cap,
                "transactRemote " + descriptor + " code=" + code);
        policy.audit(requestingPackage, cap, "transactRemote " + descriptor + " code=" + code, decision);
        if (decision != PolicyEngine.Decision.ALLOW) return Outcome.DENIED_BY_POLICY;
        if (handler == null) return Outcome.NO_HANDLER;
        try {
            boolean handled = target != null
                    ? handler.transact(requestingPackage, target, code, data, reply, flags)
                    : handler.transact(requestingPackage, code, data, reply, flags);
            return handled ? Outcome.HANDLED : Outcome.NOT_HANDLED;
        } catch (Exception e) {
            return Outcome.ERROR;
        }
    }

    /** Well-known descriptors Shizuku apps wrap, for handler registration. */
    public static final class Descriptors {
        public static final String PACKAGE_MANAGER = "android.content.pm.IPackageManager";
        public static final String ACTIVITY_MANAGER = "android.app.IActivityManager";
        public static final String APP_OPS = "com.android.internal.app.IAppOpsService";
        public static final String WINDOW_MANAGER = "android.view.IWindowManager";
        public static final String CLIPBOARD = "android.content.IClipboard";
        public static final String INPUT_MANAGER = "android.hardware.input.IInputManager";
        public static final String POWER_MANAGER = "android.os.IPowerManager";
        public static final String NOTIFICATION_MANAGER = "android.app.INotificationManager";
        public static final String LOCATION_MANAGER = "android.location.ILocationManager";
        public static final String TELEPHONY = "com.android.internal.telephony.ITelephony";
        private Descriptors() {}
    }
}

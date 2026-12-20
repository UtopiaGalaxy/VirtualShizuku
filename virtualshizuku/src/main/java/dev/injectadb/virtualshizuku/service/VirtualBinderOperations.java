package dev.injectadb.virtualshizuku.service;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.VirtualShell;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-Java implementations of the privileged Binder writes and queries
 * exposed through {@code transactRemote}. All state changes go through the
 * shared {@link VirtualSystemServices} and {@link VirtualShell.DeviceSink} so
 * shell commands and Binder calls observe the same virtual container.
 *
 * <p>No Android classes are imported. Android objects that arrive as decoded
 * AIDL arguments (ClipData, InputEvent, PersistableBundle) are inspected by
 * reflection; the app-side handler wraps textual/untyped results back into
 * Android types before writing the reply Parcel.</p>
 */
public final class VirtualBinderOperations {
    /** Resolves an AppOps op code to its public name (for example "android:camera"). */
    public interface OpNameResolver {
        String opName(int code);
    }

    /** Result of dispatching one Binder method. */
    public static final class Result {
        public final boolean handled;
        public final Object value;
        public final Throwable error;

        private Result(boolean handled, Object value, Throwable error) {
            this.handled = handled;
            this.value = value;
            this.error = error;
        }

        public static Result unhandled() {
            return new Result(false, null, null);
        }

        public static Result ok(Object value) {
            return new Result(true, value, null);
        }

        public static Result error(Throwable error) {
            return new Result(true, null, error);
        }
    }

    // PackageManager.COMPONENT_ENABLED_STATE_* values.
    private static final int STATE_ENABLED = 1;
    private static final int STATE_DISABLED_USER = 3;
    // PackageManager.USER_ALL / USER_CURRENT.
    private static final int USER_ALL = -1;
    private static final int USER_CURRENT = -2;

    private static final Map<String, Map<String, Capability>> CAPABILITIES;

    static {
        Map<String, Map<String, Capability>> all = new LinkedHashMap<>();

        Map<String, Capability> pms = new LinkedHashMap<>();
        pms.put("setApplicationEnabledSetting", Capability.PACKAGE_FREEZE);
        pms.put("getApplicationEnabledSetting", Capability.PACKAGE_VISIBILITY);
        pms.put("setApplicationHiddenSettingAsUser", Capability.PACKAGE_FREEZE);
        pms.put("getApplicationHiddenSettingAsUser", Capability.PACKAGE_VISIBILITY);
        pms.put("setPackagesSuspendedAsUser", Capability.PACKAGE_FREEZE);
        pms.put("isPackageSuspendedForUser", Capability.PACKAGE_VISIBILITY);
        pms.put("setPackageStoppedState", Capability.PACKAGE_FREEZE);
        pms.put("grantRuntimePermission", Capability.PACKAGE_FREEZE);
        pms.put("revokeRuntimePermission", Capability.PACKAGE_FREEZE);
        all.put(RemoteTransactRouter.Descriptors.PACKAGE_MANAGER,
                Collections.unmodifiableMap(pms));

        Map<String, Capability> ams = new LinkedHashMap<>();
        for (String method : new String[]{
                "forceStopPackage", "forceStopPackageEvenWhenStopping",
                "killBackgroundProcesses", "killApplicationProcess",
                "killApplication", "killUid", "killAllBackgroundProcesses"}) {
            ams.put(method, Capability.APP_SCHEDULING);
        }
        ams.put("startActivityAsUser", Capability.APP_SCHEDULING);
        all.put(RemoteTransactRouter.Descriptors.ACTIVITY_MANAGER,
                Collections.unmodifiableMap(ams));

        Map<String, Capability> wms = new LinkedHashMap<>();
        for (String method : new String[]{
                "setForcedDisplaySize", "clearForcedDisplaySize",
                "setForcedDisplayDensityForUser", "clearForcedDisplayDensityForUser",
                "getBaseDisplayDensity",
                "freezeRotation", "freezeDisplayRotation",
                "thawRotation", "thawDisplayRotation",
                "isRotationFrozen", "isDisplayRotationFrozen",
                "getDefaultDisplayRotation"}) {
            wms.put(method, Capability.SETTINGS_WRITE);
        }
        all.put(RemoteTransactRouter.Descriptors.WINDOW_MANAGER,
                Collections.unmodifiableMap(wms));

        Map<String, Capability> input = new LinkedHashMap<>();
        input.put("injectInputEvent", Capability.INPUT_INJECTION);
        input.put("tryPointerSpeed", Capability.INPUT_INJECTION);
        all.put(RemoteTransactRouter.Descriptors.INPUT_MANAGER,
                Collections.unmodifiableMap(input));

        Map<String, Capability> clipboard = new LinkedHashMap<>();
        for (String method : new String[]{
                "setPrimaryClip", "getPrimaryClip", "getPrimaryClipDescription",
                "hasPrimaryClip", "hasClipboardText", "clearPrimaryClip"}) {
            clipboard.put(method, Capability.CLIPBOARD);
        }
        all.put(RemoteTransactRouter.Descriptors.CLIPBOARD,
                Collections.unmodifiableMap(clipboard));

        Map<String, Capability> appOps = new LinkedHashMap<>();
        for (String method : new String[]{
                "setMode", "setUidMode", "resetAllModes", "resetPackageOpsNoHistory"}) {
            appOps.put(method, Capability.APP_OPS_WRITE);
        }
        all.put(RemoteTransactRouter.Descriptors.APP_OPS,
                Collections.unmodifiableMap(appOps));

        CAPABILITIES = Collections.unmodifiableMap(all);
    }

    private final VirtualSystemServices services;
    private final VirtualShell.DeviceSink device;
    private final OpNameResolver resolver;
    private final Map<String, int[]> touchDown = new ConcurrentHashMap<>();
    private volatile int lastPointerSpeed;

    public VirtualBinderOperations(VirtualSystemServices services,
                                   VirtualShell.DeviceSink device,
                                   OpNameResolver resolver) {
        this.services = services;
        this.device = device;
        this.resolver = resolver;
    }

    /** Capability required for a direct method, or null when unsupported. */
    public Capability capabilityFor(String descriptor, String methodName) {
        if (descriptor == null || methodName == null) return null;
        Map<String, Capability> methods = CAPABILITIES.get(descriptor);
        return methods != null ? methods.get(methodName) : null;
    }

    /** Last value accepted by {@code IInputManager.tryPointerSpeed}. */
    public int lastPointerSpeed() {
        return lastPointerSpeed;
    }

    public Result handle(String requestingPackage, String descriptor,
                         String methodName, Object[] args) {
        if (capabilityFor(descriptor, methodName) == null) return Result.unhandled();
        Object[] a = args != null ? args : new Object[0];
        try {
            switch (descriptor) {
                case RemoteTransactRouter.Descriptors.PACKAGE_MANAGER:
                    return handlePackage(requestingPackage, methodName, a);
                case RemoteTransactRouter.Descriptors.ACTIVITY_MANAGER:
                    return handleActivity(requestingPackage, methodName, a);
                case RemoteTransactRouter.Descriptors.WINDOW_MANAGER:
                    return handleWindow(requestingPackage, methodName, a);
                case RemoteTransactRouter.Descriptors.INPUT_MANAGER:
                    return handleInput(requestingPackage, methodName, a);
                case RemoteTransactRouter.Descriptors.CLIPBOARD:
                    return handleClipboard(requestingPackage, methodName, a);
                case RemoteTransactRouter.Descriptors.APP_OPS:
                    return handleAppOps(requestingPackage, methodName, a);
                default:
                    return Result.unhandled();
            }
        } catch (RuntimeException e) {
            return Result.error(e);
        }
    }

    // ---- IPackageManager ----

    private Result handlePackage(String req, String method, Object[] a) {
        switch (method) {
            case "setApplicationEnabledSetting": {
                String pkg = stringArg(a, 0);
                int newState = intArg(a, 1, -1);
                int userId = intArg(a, 3, 0);
                requireMutablePackage(req, pkg);
                requireAcceptedUserId(userId);
                boolean enabled;
                switch (newState) {
                    case 0: // COMPONENT_ENABLED_STATE_DEFAULT
                    case 1: // COMPONENT_ENABLED_STATE_ENABLED
                        enabled = true;
                        break;
                    case 2: // COMPONENT_ENABLED_STATE_DISABLED
                    case 3: // COMPONENT_ENABLED_STATE_DISABLED_USER
                    case 4: // COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
                        enabled = false;
                        break;
                    default:
                        throw new IllegalArgumentException(
                                "Invalid enabled state: " + newState);
                }
                if (!services.packages.setEnabled(req, pkg, enabled)) {
                    throw new IllegalStateException(
                            "Failed to update package state: " + pkg);
                }
                return Result.ok(null);
            }
            case "getApplicationEnabledSetting": {
                String pkg = stringArg(a, 0);
                requireInstalledPackage(req, pkg);
                boolean enabled = VirtualPackageService.ANDROID_PACKAGE.equals(pkg)
                        || services.packages.isEnabled(req, pkg);
                return Result.ok(enabled ? STATE_ENABLED : STATE_DISABLED_USER);
            }
            case "setApplicationHiddenSettingAsUser": {
                String pkg = stringArg(a, 0);
                boolean hidden = boolArg(a, 1, false);
                requireMutablePackage(req, pkg);
                if (!services.packages.setHidden(req, pkg, hidden)) {
                    throw new IllegalStateException(
                            "Failed to update hidden state: " + pkg);
                }
                return Result.ok(Boolean.TRUE);
            }
            case "getApplicationHiddenSettingAsUser": {
                String pkg = stringArg(a, 0);
                requireInstalledPackage(req, pkg);
                boolean hidden = !VirtualPackageService.ANDROID_PACKAGE.equals(pkg)
                        && services.packages.isHidden(req, pkg);
                return Result.ok(Boolean.valueOf(hidden));
            }
            case "setPackagesSuspendedAsUser": {
                String[] names = stringArrayArg(a, 0);
                boolean suspended = boolArg(a, 1, false);
                List<String> failed = new ArrayList<>();
                if (names != null) {
                    for (String pkg : names) {
                        boolean ok = pkg != null && !pkg.isEmpty()
                                && !VirtualPackageService.ANDROID_PACKAGE.equals(pkg)
                                && services.packages.isInstalled(req, pkg)
                                && services.packages.setEnabled(req, pkg, !suspended);
                        if (!ok) failed.add(pkg != null ? pkg : "");
                    }
                }
                return Result.ok(failed.toArray(new String[0]));
            }
            case "isPackageSuspendedForUser": {
                String pkg = stringArg(a, 0);
                if (pkg == null || pkg.isEmpty()) return Result.ok(Boolean.FALSE);
                if (!services.packages.isInstalled(req, pkg)
                        || VirtualPackageService.ANDROID_PACKAGE.equals(pkg)) {
                    return Result.ok(Boolean.FALSE);
                }
                return Result.ok(Boolean.valueOf(!services.packages.isEnabled(req, pkg)));
            }
            case "setPackageStoppedState": {
                String pkg = stringArg(a, 0);
                boolean stopped = boolArg(a, 1, false);
                requireMutablePackage(req, pkg);
                if (stopped) forceStopOrThrow(req, pkg);
                return Result.ok(null);
            }
            case "grantRuntimePermission":
            case "revokeRuntimePermission": {
                boolean grant = method.startsWith("grant");
                String pkg = stringArg(a, 0);
                String permission = stringArg(a, 1);
                requireMutablePackage(req, pkg);
                if (permission == null || permission.isEmpty()) {
                    throw new IllegalArgumentException("Missing permission name");
                }
                if (!services.packages.hasRequestedPermission(req, pkg, permission)) {
                    throw new SecurityException(
                            "Permission not requested by package: " + permission);
                }
                if (!services.packages.grantPermission(req, pkg, permission, grant)) {
                    throw new IllegalStateException(
                            "Failed to " + (grant ? "grant" : "revoke")
                                    + " permission " + permission + " for " + pkg);
                }
                return Result.ok(null);
            }
            default:
                return Result.unhandled();
        }
    }

    // ---- IActivityManager ----

    private Result handleActivity(String req, String method, Object[] a) {
        switch (method) {
            case "forceStopPackage":
            case "forceStopPackageEvenWhenStopping":
            case "killBackgroundProcesses": {
                forceStopPackageOrThrow(req, stringArg(a, 0));
                return Result.ok(null);
            }
            case "killApplicationProcess": {
                String processName = stringArg(a, 0);
                if (processName == null || processName.isEmpty()) {
                    throw new IllegalArgumentException("Missing process name");
                }
                int colon = processName.indexOf(':');
                String base = colon >= 0 ? processName.substring(0, colon) : processName;
                forceStopPackageOrThrow(req, base);
                return Result.ok(null);
            }
            case "killApplication": {
                forceStopPackageOrThrow(req, firstString(a));
                return Result.ok(null);
            }
            case "killUid": {
                int appId = intArg(a, 0, -1);
                List<String> packages = services.packages.packagesForUid(req, appId);
                if (packages.isEmpty()) {
                    throw new IllegalArgumentException("No packages for uid: " + appId);
                }
                for (String pkg : packages) {
                    forceStopOrThrow(req, pkg);
                }
                return Result.ok(null);
            }
            case "killAllBackgroundProcesses": {
                for (VirtualPackageService.Entry entry : services.packages.packages(req)) {
                    if (entry.system) continue;
                    forceStopOrThrow(req, entry.packageName);
                }
                return Result.ok(null);
            }
            case "startActivityAsUser": {
                Object intent = findIntentArg(a);
                if (intent == null) {
                    throw new IllegalArgumentException("Missing intent");
                }
                launchIntent(req, intent);
                // ActivityManager.START_SUCCESS
                return Result.ok(0);
            }
            default:
                return Result.unhandled();
        }
    }

    private void launchIntent(String req, Object intent) {
        String pkg = null;
        String activityClass = null;
        Object component = invokeNoArg(intent, "getComponent");
        if (component != null) {
            Object pkgValue = invokeNoArg(component, "getPackageName");
            Object classValue = invokeNoArg(component, "getClassName");
            if (pkgValue instanceof String) pkg = (String) pkgValue;
            if (classValue instanceof String) activityClass = (String) classValue;
        }
        if (pkg == null || pkg.isEmpty()) {
            Object pkgValue = invokeNoArg(intent, "getPackage");
            if (pkgValue instanceof String) pkg = (String) pkgValue;
        }
        if (pkg == null || pkg.isEmpty()) {
            throw new IllegalArgumentException("Missing intent package");
        }
        if (!services.packages.isInstalled(req, pkg)) {
            throw new IllegalArgumentException("Unknown package: " + pkg);
        }
        if (!services.activities.start(req, pkg, activityClass)) {
            throw new IllegalStateException("Failed to start activity: " + pkg);
        }
    }

    private static Object findIntentArg(Object[] args) {
        if (args == null) return null;
        for (Object value : args) {
            if (value == null) continue;
            try {
                value.getClass().getMethod("getComponent");
                return value;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            Method method = target.getClass().getMethod(name);
            return method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void forceStopPackageOrThrow(String req, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            throw new IllegalArgumentException("Missing package name");
        }
        if (VirtualPackageService.ANDROID_PACKAGE.equals(pkg)) {
            throw new SecurityException("Cannot stop system package: " + pkg);
        }
        if (!services.packages.isInstalled(req, pkg)) {
            throw new IllegalArgumentException("Unknown package: " + pkg);
        }
        forceStopOrThrow(req, pkg);
    }

    private void forceStopOrThrow(String req, String pkg) {
        if (!services.activities.forceStop(req, pkg)) {
            throw new IllegalStateException("forceStop failed: " + pkg);
        }
    }

    // ---- IWindowManager ----

    private Result handleWindow(String req, String method, Object[] a) {
        switch (method) {
            case "setForcedDisplaySize": {
                requireDisplayId(intArg(a, 0, -1));
                int width = intArg(a, 1, -1);
                int height = intArg(a, 2, -1);
                if (width <= 0 || height <= 0) {
                    throw new IllegalArgumentException("Display size must be positive");
                }
                services.display.setOverrideSize(width, height);
                return Result.ok(null);
            }
            case "clearForcedDisplaySize": {
                requireDisplayId(intArg(a, 0, -1));
                services.display.resetOverrideSize();
                return Result.ok(null);
            }
            case "setForcedDisplayDensityForUser": {
                requireDisplayId(intArg(a, 0, -1));
                int density = intArg(a, 1, -1);
                if (density <= 0) {
                    throw new IllegalArgumentException("Density must be positive");
                }
                services.display.setOverrideDensity(density);
                return Result.ok(null);
            }
            case "clearForcedDisplayDensityForUser": {
                requireDisplayId(intArg(a, 0, -1));
                services.display.resetOverrideDensity();
                return Result.ok(null);
            }
            case "getBaseDisplayDensity": {
                requireDisplayId(intArg(a, 0, -1));
                return Result.ok(services.display.physicalDensity());
            }
            case "freezeRotation": {
                int rotation = intArg(a, 0, -1);
                requireValidRotation(rotation);
                services.display.freezeRotation(rotation);
                return Result.ok(null);
            }
            case "freezeDisplayRotation": {
                requireDisplayId(intArg(a, 0, -1));
                int rotation = intArg(a, 1, -1);
                requireValidRotation(rotation);
                services.display.freezeRotation(rotation);
                return Result.ok(null);
            }
            case "thawRotation": {
                services.display.thawRotation();
                return Result.ok(null);
            }
            case "thawDisplayRotation": {
                requireDisplayId(intArg(a, 0, -1));
                services.display.thawRotation();
                return Result.ok(null);
            }
            case "isRotationFrozen":
                return Result.ok(Boolean.valueOf(services.display.isRotationFrozen()));
            case "isDisplayRotationFrozen": {
                requireDisplayId(intArg(a, 0, -1));
                return Result.ok(Boolean.valueOf(services.display.isRotationFrozen()));
            }
            case "getDefaultDisplayRotation":
                return Result.ok(services.display.rotation());
            default:
                return Result.unhandled();
        }
    }

    private static void requireDisplayId(int displayId) {
        if (displayId != 0) {
            throw new IllegalArgumentException("Unsupported display id: " + displayId);
        }
    }

    private static void requireValidRotation(int rotation) {
        if (rotation != -1 && (rotation < 0 || rotation > 3)) {
            throw new IllegalArgumentException("Invalid rotation: " + rotation);
        }
    }

    // ---- IInputManager ----

    private Result handleInput(String req, String method, Object[] a) {
        switch (method) {
            case "injectInputEvent": {
                Object event = arg(a, 0);
                if (event == null) {
                    throw new IllegalArgumentException("Missing input event");
                }
                int mode = intArg(a, 1, 0);
                return Result.ok(Boolean.valueOf(injectEvent(req, event, mode)));
            }
            case "tryPointerSpeed": {
                int speed = intArg(a, 0, Integer.MIN_VALUE);
                if (speed < -7 || speed > 7) {
                    throw new IllegalArgumentException(
                            "Pointer speed out of range: " + speed);
                }
                lastPointerSpeed = speed;
                return Result.ok(null);
            }
            default:
                return Result.unhandled();
        }
    }

    private boolean injectEvent(String req, Object event, int mode) {
        Class<?> type = event.getClass();
        boolean key = isKind(type, "KeyEvent")
                || (hasMethod(type, "getKeyCode") && hasMethod(type, "getAction"));
        if (key) return injectKeyEvent(req, event);
        boolean motion = isKind(type, "MotionEvent")
                || ((hasMethod(type, "getAction") || hasMethod(type, "getActionMasked"))
                && hasMethod(type, "getX") && hasMethod(type, "getY"));
        if (motion) return injectMotionEvent(req, event);
        return false;
    }

    private boolean injectKeyEvent(String req, Object event) {
        Number action = numberMethod(event, "getAction");
        if (action == null) action = numberMethod(event, "getActionMasked");
        Number keyCode = numberMethod(event, "getKeyCode");
        if (action == null || keyCode == null) return false;
        int a = action.intValue();
        if (a == 0) { // ACTION_DOWN
            ShellCommandHandler.ShellResult result = injectShell(req,
                    new String[]{"keyevent", String.valueOf(keyCode.intValue())});
            return result != null && result.exitCode == 0;
        }
        if (a == 1) { // ACTION_UP: injected on DOWN, avoid duplicate injection
            return true;
        }
        return false;
    }

    private boolean injectMotionEvent(String req, Object event) {
        Number action = numberMethod(event, "getActionMasked");
        if (action == null) action = numberMethod(event, "getAction");
        Number x = numberMethod(event, "getX");
        Number y = numberMethod(event, "getY");
        if (action == null || x == null || y == null) return false;
        int a = action.intValue();
        int px = x.intValue();
        int py = y.intValue();
        String key = req == null ? "" : req;
        if (a == 0) { // ACTION_DOWN
            touchDown.put(key, new int[]{px, py});
            return true;
        }
        if (a == 1) { // ACTION_UP
            int[] down = touchDown.remove(key);
            int x1 = down != null ? down[0] : px;
            int y1 = down != null ? down[1] : py;
            String[] argv;
            if (x1 == px && y1 == py) {
                argv = new String[]{"tap", String.valueOf(px), String.valueOf(py)};
            } else {
                argv = new String[]{"swipe", String.valueOf(x1), String.valueOf(y1),
                        String.valueOf(px), String.valueOf(py), "300"};
            }
            ShellCommandHandler.ShellResult result = injectShell(req, argv);
            return result != null && result.exitCode == 0;
        }
        if (a == 3) { // ACTION_CANCEL
            touchDown.remove(key);
            return true;
        }
        // Pointer move/down variants carry no extra action beyond the down/up
        // gesture that was already recorded.
        return true;
    }

    private ShellCommandHandler.ShellResult injectShell(String req, String[] argv) {
        if (device == null) return null;
        try {
            return device.input(req, argv);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---- IClipboard ----

    private Result handleClipboard(String req, String method, Object[] a) {
        switch (method) {
            case "setPrimaryClip": {
                String text = arg(a, 0) != null
                        ? VirtualClipboardService.textOf(arg(a, 0)) : "";
                if (!services.clipboard.set(req, text)) {
                    throw new IllegalStateException("Clipboard write failed");
                }
                return Result.ok(null);
            }
            case "getPrimaryClip":
            case "getPrimaryClipDescription": {
                String text = services.clipboard.get(req);
                return Result.ok(text == null || text.isEmpty() ? null : text);
            }
            case "hasPrimaryClip":
            case "hasClipboardText":
                return Result.ok(Boolean.valueOf(services.clipboard.has(req)));
            case "clearPrimaryClip":
                services.clipboard.clear(req);
                return Result.ok(null);
            default:
                return Result.unhandled();
        }
    }

    // ---- IAppOpsService ----

    private Result handleAppOps(String req, String method, Object[] a) {
        switch (method) {
            case "setMode": {
                int code = intArg(a, 0, -1);
                String pkg = stringArg(a, 2);
                int mode = intArg(a, 3, -1);
                String op = requireOp(code);
                String modeName = modeName(mode);
                requireInstalledPackage(req, pkg);
                if (!services.appOps.set(req, pkg, op, modeName)) {
                    throw new IllegalStateException(
                            "Failed to set app op " + op + " for " + pkg);
                }
                return Result.ok(null);
            }
            case "setUidMode": {
                int code = intArg(a, 0, -1);
                int uid = intArg(a, 1, -1);
                int mode = intArg(a, 2, -1);
                String op = requireOp(code);
                String modeName = modeName(mode);
                List<String> packages = services.packages.packagesForUid(req, uid);
                if (packages.isEmpty()) {
                    throw new IllegalArgumentException("No packages for uid: " + uid);
                }
                for (String pkg : packages) {
                    if (!services.appOps.set(req, pkg, op, modeName)) {
                        throw new IllegalStateException(
                                "Failed to set app op " + op + " for " + pkg);
                    }
                }
                return Result.ok(null);
            }
            case "resetAllModes": {
                String pkg = stringArg(a, 1);
                if (pkg != null && !pkg.isEmpty()) {
                    requireInstalledPackage(req, pkg);
                    if (!services.appOps.reset(req, pkg, null)) {
                        throw new IllegalStateException(
                                "Failed to reset app ops for " + pkg);
                    }
                } else {
                    for (VirtualPackageService.Entry entry
                            : services.packages.packages(req)) {
                        if (entry.system) continue;
                        if (!services.appOps.reset(req, entry.packageName, null)) {
                            throw new IllegalStateException(
                                    "Failed to reset app ops for " + entry.packageName);
                        }
                    }
                }
                return Result.ok(null);
            }
            case "resetPackageOpsNoHistory": {
                String pkg = stringArg(a, 0);
                requireInstalledPackage(req, pkg);
                if (!services.appOps.reset(req, pkg, null)) {
                    throw new IllegalStateException(
                            "Failed to reset app ops for " + pkg);
                }
                return Result.ok(null);
            }
            default:
                return Result.unhandled();
        }
    }

    private String requireOp(int code) {
        String op = resolver != null ? resolver.opName(code) : null;
        if (op == null || op.isEmpty()) {
            throw new IllegalArgumentException("Unknown app op code: " + code);
        }
        return op;
    }

    private static String modeName(int mode) {
        switch (mode) {
            case 0: return "allow";
            case 1: return "ignore";
            case 2: return "deny";
            case 3: return "default";
            case 4: return "foreground";
            default:
                throw new IllegalArgumentException("Invalid app op mode: " + mode);
        }
    }

    // ---- validation helpers ----

    private void requireInstalledPackage(String req, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            throw new IllegalArgumentException("Missing package name");
        }
        if (!services.packages.isInstalled(req, pkg)) {
            throw new IllegalArgumentException("Unknown package: " + pkg);
        }
    }

    private void requireMutablePackage(String req, String pkg) {
        requireInstalledPackage(req, pkg);
        if (VirtualPackageService.ANDROID_PACKAGE.equals(pkg)) {
            throw new SecurityException("Cannot modify system package: " + pkg);
        }
    }

    private static void requireAcceptedUserId(int userId) {
        if (userId != 0 && userId != USER_ALL && userId != USER_CURRENT) {
            throw new IllegalArgumentException("Unsupported user id: " + userId);
        }
    }

    // ---- argument helpers ----

    private static Object arg(Object[] args, int index) {
        return args != null && index >= 0 && index < args.length ? args[index] : null;
    }

    private static String stringArg(Object[] args, int index) {
        Object value = arg(args, index);
        return value instanceof String ? (String) value : null;
    }

    private static int intArg(Object[] args, int index, int fallback) {
        Object value = arg(args, index);
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }

    private static boolean boolArg(Object[] args, int index, boolean fallback) {
        Object value = arg(args, index);
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) return ((Number) value).intValue() != 0;
        return fallback;
    }

    private static String[] stringArrayArg(Object[] args, int index) {
        Object value = arg(args, index);
        if (value instanceof String[]) return (String[]) value;
        if (value instanceof List) {
            List<?> list = (List<?>) value;
            String[] out = new String[list.size()];
            for (int i = 0; i < out.length; i++) {
                Object item = list.get(i);
                out[i] = item != null ? String.valueOf(item) : null;
            }
            return out;
        }
        return null;
    }

    private static String firstString(Object[] args) {
        if (args == null) return null;
        for (Object value : args) {
            if (value instanceof String) return (String) value;
        }
        return null;
    }

    // ---- reflection helpers for Android input event objects ----

    private static boolean isKind(Class<?> type, String simpleName) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (simpleName.equals(current.getSimpleName())) return true;
        }
        return false;
    }

    private static boolean hasMethod(Class<?> type, String name) {
        try {
            type.getMethod(name);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Number numberMethod(Object target, String name) {
        try {
            Method method = target.getClass().getMethod(name);
            try {
                method.setAccessible(true);
            } catch (Throwable ignored) {
            }
            Object value = method.invoke(target);
            return value instanceof Number ? (Number) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}

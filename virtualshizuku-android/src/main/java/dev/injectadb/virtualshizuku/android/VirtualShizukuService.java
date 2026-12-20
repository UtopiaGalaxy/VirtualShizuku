package dev.injectadb.virtualshizuku.android;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.VirtualFileTransfer;
import dev.injectadb.virtualshizuku.VirtualShell;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter;
import dev.injectadb.virtualshizuku.userservice.UserServiceRegistry;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * VirtualShizuku server binder: impersonates IShizukuService inside the
 * container. One instance lives in the host process; it is delivered to
 * virtual apps through their ShizukuProvider (see BinderDelivery).
 *
 * Identity model: callers are virtual packages, identified by the package
 * name they attach with (cross-checked by the integration layer against
 * the container's process table; Binder.getCallingUid() alone is the host
 * app uid inside a sandbox and must not be trusted as app identity).
 */
public final class VirtualShizukuService extends Binder {

    /** Permission grants, persisted by the integration layer. */
    public interface PermissionStore {
        boolean isGranted(String packageName);
        void setGranted(String packageName, boolean granted);
    }

    /** Asks the user (host UI) to approve a package. Result via callback. */
    public interface PermissionPrompter {
        void prompt(String packageName, int requestCode);
    }

    /**
     * Resolves the package of the virtual app that owns the current process.
     * The integration layer supplies this so a caller cannot gain another
     * app's grant by claiming its package name in attachApplication.
     */
    public interface PackageIdentity {
        String currentPackage();
    }

    /**
     * Routes transactRemote (BinderWrapper) calls. Implementations must
     * dispatch by target descriptor to virtual services / policy-filtered
     * proxies. Blindly forwarding to the real system service would leak
     * host identity and bypass container virtualization, so the default
     * implementation denies.
     */
    public interface RemoteTransactHandler {
        boolean transact(String packageName, IBinder target, int code,
                         Parcel data, Parcel reply, int flags) throws RemoteException;
    }

    private final VirtualShell shell;
    private final PermissionStore permissions;
    private final PermissionPrompter prompter;
    private final RemoteTransactHandler remoteTransact;
    private final Map<String, IBinder> clients = new ConcurrentHashMap<>();
    private final Map<Integer, String> pidToPackage = new ConcurrentHashMap<>();
    private final Map<String, String> properties = new ConcurrentHashMap<>();
    private final Set<String> rationaleShown = new HashSet<>();
    private final Map<Integer, VirtualFileTransfer.PushSession> pushSessions =
            new ConcurrentHashMap<>();
    private final Map<Integer, VirtualFileTransfer.PullSession> pullSessions =
            new ConcurrentHashMap<>();
    private final AtomicInteger nextTransferId = new AtomicInteger(1);
    private volatile RemoteTransactRouter router;
    private volatile UserServiceRegistry userServices;
    private volatile PackageIdentity packageIdentity;

    public void setRouter(RemoteTransactRouter router) { this.router = router; }
    public void setUserServiceRegistry(UserServiceRegistry r) { this.userServices = r; }
    public void setPackageIdentity(PackageIdentity identity) { this.packageIdentity = identity; }

    public VirtualShizukuService(VirtualShell shell, PermissionStore permissions,
                                 PermissionPrompter prompter, RemoteTransactHandler remoteTransact) {
        this.shell = shell;
        this.permissions = permissions;
        this.prompter = prompter;
        this.remoteTransact = remoteTransact != null ? remoteTransact : (pkg, t, c, d, r, f) -> false;
        attachInterface(null, ShizukuProtocol.DESCRIPTOR);
    }

    /** Called by host UI after the user decides on a permission prompt. */
    public void onPermissionDecision(String packageName, int requestCode, boolean allowed) {
        if (allowed) permissions.setGranted(packageName, true);
        IBinder client = clients.get(packageName);
        if (client == null) return;
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuApplication");
            data.writeInt(requestCode);
            Bundle bundle = new Bundle();
            bundle.putBoolean(ShizukuProtocol.KEY_PERMISSION_REPLY_ALLOWED, allowed);
            bundle.putBoolean(ShizukuProtocol.KEY_PERMISSION_REPLY_ONETIME, false);
            data.writeInt(1);
            bundle.writeToParcel(data, 0);
            client.transact(ShizukuProtocol.TX_APP_DISPATCH_PERMISSION_RESULT, data, null, FLAG_ONEWAY);
        } catch (RemoteException ignored) {
        } finally {
            data.recycle();
        }
    }

    /**
     * Package of the calling virtual app. The process-local identity is
     * authoritative when the integration layer provides it; the
     * attachApplication package is only a fallback for stand-alone tests
     * and old integrations.
     */
    private String callingPackage() {
        PackageIdentity identity = packageIdentity;
        if (identity != null) {
            try {
                String actual = identity.currentPackage();
                if (actual != null && !actual.isEmpty()) return actual;
            } catch (Throwable ignored) {
            }
        }
        String pkg = pidToPackage.get(Binder.getCallingPid());
        return pkg != null ? pkg : "unknown";
    }

    private void enforceGranted(String pkg) {
        if (!permissions.isGranted(pkg)) {
            throw new SecurityException("VirtualShizuku permission not granted for " + pkg);
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        switch (code) {
            case ShizukuProtocol.TX_TRANSACT_REMOTE: {
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                String pkg = callingPackage();
                enforceGranted(pkg);
                IBinder target = data.readStrongBinder();
                int targetCode = data.readInt();
                int targetFlags = data.readInt(); // v13 client writes flags
                Parcel inner = Parcel.obtain();
                try {
                    inner.appendFrom(data, data.dataPosition(), data.dataAvail());
                    // Parcel.appendFrom leaves the destination position at the
                    // end of the copied data; AIDL handlers call
                    // enforceInterface() first, which must start at offset 0.
                    inner.setDataPosition(0);
                    boolean handled = false;
                    RemoteTransactRouter.Outcome outcome = null;
                    if (router != null && target != null) {
                        outcome = router.route(pkg, target,
                                target.getInterfaceDescriptor(), targetCode, inner, reply, targetFlags);
                        handled = outcome == RemoteTransactRouter.Outcome.HANDLED;
                    }
                    if (!handled && target != null
                            && outcome != RemoteTransactRouter.Outcome.DENIED_BY_POLICY
                            && remoteTransact != null) {
                        handled = remoteTransact.transact(pkg, target, targetCode, inner, reply, targetFlags);
                    }
                    if (!handled) {
                        String descriptor = target != null
                                ? target.getInterfaceDescriptor() : "null";
                        String reason = outcome == RemoteTransactRouter.Outcome.DENIED_BY_POLICY
                                ? "denied by policy: "
                                : "remote transact not routed yet: ";
                        reply.writeException(new SecurityException(
                                "VirtualShizuku: " + reason + descriptor));
                    }
                } finally {
                    inner.recycle();
                }
                return true;
            }
            case ShizukuProtocol.TX_GET_VERSION:
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                reply.writeNoException();
                reply.writeInt(ShizukuProtocol.SERVER_VERSION);
                return true;
            case ShizukuProtocol.TX_GET_UID:
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                reply.writeNoException();
                reply.writeInt(ShizukuProtocol.VIRTUAL_SHELL_UID);
                return true;
            case ShizukuProtocol.TX_CHECK_PERMISSION: {
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                data.readString();
                reply.writeNoException();
                reply.writeInt(permissions.isGranted(callingPackage()) ? 0 : -1);
                return true;
            }
            case ShizukuProtocol.TX_NEW_PROCESS: {
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                String pkg = callingPackage();
                enforceGranted(pkg);
                String[] cmd = data.createStringArray();
                String[] env = data.createStringArray();
                String dir = data.readString();
                try {
                    RemoteProcessStub process = RemoteProcessStub.start(shell, pkg, cmd, env, dir);
                    reply.writeNoException();
                    reply.writeStrongBinder(process);
                } catch (Throwable t) {
                    reply.writeException(asException(t));
                }
                return true;
            }
            case ShizukuProtocol.TX_GET_SELINUX_CONTEXT:
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                reply.writeNoException();
                reply.writeString(ShizukuProtocol.SELINUX_CONTEXT);
                return true;
            case ShizukuProtocol.TX_GET_SYSTEM_PROPERTY: {
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                String name = data.readString();
                String def = data.readString();
                reply.writeNoException();
                reply.writeString(dev.injectadb.api.Compat.getOrDefault(properties, name, def != null ? def : ""));
                return true;
            }
            case ShizukuProtocol.TX_SET_SYSTEM_PROPERTY: {
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                enforceGranted(callingPackage());
                String name = data.readString();
                String value = data.readString();
                if (name != null) properties.put(name, value != null ? value : "");
                reply.writeNoException();
                return true;
            }
            case ShizukuProtocol.TX_ADD_USER_SERVICE:
            case ShizukuProtocol.TX_REMOVE_USER_SERVICE: {
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                String pkg = callingPackage();
                enforceGranted(pkg);
                IBinder connection = data.readStrongBinder();
                Bundle args = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                int result = -1;
                if (userServices != null && args != null) {
                    UserServiceRegistry.Args ua = parseUserServiceArgs(pkg, args);
                    if (ua != null) {
                        if (code == ShizukuProtocol.TX_ADD_USER_SERVICE) {
                            result = userServices.add(ua);
                            Object binder = userServices.binderFor(ua);
                            if (result >= 0 && binder instanceof IBinder && connection != null) {
                                sendUserServiceConnected(connection, (IBinder) binder);
                            }
                        } else {
                            result = userServices.remove(ua);
                        }
                    }
                }
                reply.writeNoException();
                reply.writeInt(result);
                return true;
            }
            case ShizukuProtocol.TX_REQUEST_PERMISSION: {
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                int requestCode = data.readInt();
                String pkg = callingPackage();
                if (permissions.isGranted(pkg)) {
                    onPermissionDecision(pkg, requestCode, true);
                } else if (prompter != null) {
                    rationaleShown.add(pkg);
                    prompter.prompt(pkg, requestCode);
                } else {
                    onPermissionDecision(pkg, requestCode, false);
                }
                reply.writeNoException();
                return true;
            }
            case ShizukuProtocol.TX_CHECK_SELF_PERMISSION:
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                reply.writeNoException();
                android.util.Log.d("VirtualShizuku", "checkSelfPermission "
                        + callingPackage() + " -> " + permissions.isGranted(callingPackage()));
                reply.writeInt(permissions.isGranted(callingPackage()) ? 1 : 0);
                return true;
            case ShizukuProtocol.TX_SHOULD_SHOW_RATIONALE:
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                reply.writeNoException();
                reply.writeInt(rationaleShown.contains(callingPackage()) ? 1 : 0);
                return true;
            case ShizukuProtocol.TX_ATTACH_APPLICATION:
            case ShizukuProtocol.TX_ATTACH_APPLICATION_V12: {
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                IBinder client = data.readStrongBinder();
                String pkg;
                if (code == ShizukuProtocol.TX_ATTACH_APPLICATION) {
                    Bundle args = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                    pkg = args != null ? args.getString(ShizukuProtocol.KEY_ATTACH_PACKAGE) : null;
                } else {
                    pkg = data.readString();
                }
                String claimedPackage = pkg;
                String actualPackage = null;
                PackageIdentity identity = packageIdentity;
                if (identity != null) {
                    try {
                        actualPackage = identity.currentPackage();
                    } catch (Throwable ignored) {
                    }
                }
                if (actualPackage != null && !actualPackage.isEmpty()) {
                    if (claimedPackage != null && !claimedPackage.isEmpty()
                            && !claimedPackage.equals(actualPackage)) {
                        android.util.Log.w("VirtualShizuku",
                                "attachApplication package mismatch: claimed="
                                        + claimedPackage + " actual=" + actualPackage);
                    }
                    pkg = actualPackage;
                } else {
                    if (pkg == null || pkg.isEmpty()) pkg = "unknown";
                }
                if (client != null) clients.put(pkg, client);
                pidToPackage.put(Binder.getCallingPid(), pkg);
                android.util.Log.i("VirtualShizuku", "attachApplication " + pkg
                        + " pid=" + Binder.getCallingPid()
                        + " granted=" + permissions.isGranted(pkg));
                reply.writeNoException();
                if (client != null) sendBindApplication(client, pkg);
                return true;
            }
            case ShizukuProtocol.TX_IS_HIDDEN:
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                data.readInt();
                reply.writeNoException();
                reply.writeInt(0);
                return true;
            case ShizukuProtocol.TX_GET_FLAGS_FOR_UID:
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                data.readInt(); data.readInt();
                reply.writeNoException();
                reply.writeInt(0);
                return true;
            case ShizukuProtocol.TX_UPDATE_FLAGS_FOR_UID:
            case ShizukuProtocol.TX_DISPATCH_PACKAGE_CHANGED:
            case ShizukuProtocol.TX_DISPATCH_PERMISSION_RESULT:
            case ShizukuProtocol.TX_ATTACH_USER_SERVICE:
            case ShizukuProtocol.TX_EXIT:
                // Accepted no-ops: exit() must never kill the host process.
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                if (reply != null) reply.writeNoException();
                return true;
            case ShizukuProtocol.TX_FILE_ROOT:
            case ShizukuProtocol.TX_FILE_PUSH_START:
            case ShizukuProtocol.TX_FILE_PUSH_WRITE:
            case ShizukuProtocol.TX_FILE_PUSH_FINISH:
            case ShizukuProtocol.TX_FILE_PUSH_ABORT:
            case ShizukuProtocol.TX_FILE_PULL_START:
            case ShizukuProtocol.TX_FILE_PULL_READ:
            case ShizukuProtocol.TX_FILE_PULL_FINISH:
            case ShizukuProtocol.TX_FILE_SYNC_LIST:
                data.enforceInterface(ShizukuProtocol.DESCRIPTOR);
                handleFileTransfer(callingPackage(), code, data, reply);
                return true;
            default:
                return super.onTransact(code, data, reply, flags);
        }
    }

    /**
     * Chunked external<->container transfer transactions. Every chunk is
     * bounded by {@link ShizukuProtocol#MAX_TRANSFER_CHUNK} (256 KiB), well
     * under Binder's ~1 MiB transaction limit. Unknown sessions, oversized
     * chunks and policy denials are reported as Binder exceptions; nothing is
     * silently truncated or reported as success.
     */
    private void handleFileTransfer(String pkg, int code, Parcel data, Parcel reply) {
        try {
            enforceGranted(pkg);
            switch (code) {
                case ShizukuProtocol.TX_FILE_ROOT: {
                    if (!shell.checkPolicy(pkg, Capability.FILE_ACCESS,
                            "file transfer root")) {
                        throw new SecurityException("VirtualShizuku: denied by policy: "
                                + "file transfer root");
                    }
                    String root = shell.container().resolveExternalPath(pkg, ".");
                    reply.writeNoException();
                    reply.writeString(root != null ? root : "");
                    return;
                }
                case ShizukuProtocol.TX_FILE_PUSH_START: {
                    String path = data.readString();
                    boolean append = data.readInt() != 0;
                    if (!shell.checkPolicy(pkg, Capability.FILE_ACCESS,
                            "file transfer push " + path)) {
                        throw new SecurityException("VirtualShizuku: denied by policy: "
                                + "file transfer push " + path);
                    }
                    VirtualFileTransfer.PushSession session =
                            shell.fileTransfer().openPush(pkg, path, append);
                    int id = nextTransferId.getAndIncrement();
                    pushSessions.put(id, session);
                    reply.writeNoException();
                    reply.writeInt(id);
                    return;
                }
                case ShizukuProtocol.TX_FILE_PUSH_WRITE: {
                    int id = data.readInt();
                    byte[] chunk = data.createByteArray();
                    VirtualFileTransfer.PushSession session = pushSessions.get(id);
                    if (session == null) {
                        throw new IllegalArgumentException("unknown push session: " + id);
                    }
                    if (chunk == null) chunk = new byte[0];
                    if (chunk.length > ShizukuProtocol.MAX_TRANSFER_CHUNK) {
                        throw new IllegalArgumentException("chunk too large: "
                                + chunk.length + " > " + ShizukuProtocol.MAX_TRANSFER_CHUNK);
                    }
                    int written = session.write(chunk);
                    reply.writeNoException();
                    reply.writeInt(written);
                    return;
                }
                case ShizukuProtocol.TX_FILE_PUSH_FINISH: {
                    int id = data.readInt();
                    VirtualFileTransfer.PushSession session = pushSessions.remove(id);
                    if (session == null) {
                        throw new IllegalArgumentException("unknown push session: " + id);
                    }
                    long total;
                    try {
                        total = session.finish();
                    } catch (Throwable t) {
                        session.abort();
                        throw t;
                    }
                    reply.writeNoException();
                    reply.writeLong(total);
                    return;
                }
                case ShizukuProtocol.TX_FILE_PUSH_ABORT: {
                    int id = data.readInt();
                    VirtualFileTransfer.PushSession session = pushSessions.remove(id);
                    if (session != null) session.abort();
                    reply.writeNoException();
                    return;
                }
                case ShizukuProtocol.TX_FILE_PULL_START: {
                    String path = data.readString();
                    if (!shell.checkPolicy(pkg, Capability.FILE_ACCESS,
                            "file transfer pull " + path)) {
                        throw new SecurityException("VirtualShizuku: denied by policy: "
                                + "file transfer pull " + path);
                    }
                    VirtualFileTransfer.PullSession session =
                            shell.fileTransfer().openPull(pkg, path);
                    int id = nextTransferId.getAndIncrement();
                    pullSessions.put(id, session);
                    reply.writeNoException();
                    reply.writeInt(id);
                    reply.writeLong(session.size());
                    return;
                }
                case ShizukuProtocol.TX_FILE_PULL_READ: {
                    int id = data.readInt();
                    int maxLen = data.readInt();
                    if (maxLen < 1 || maxLen > ShizukuProtocol.MAX_TRANSFER_CHUNK) {
                        throw new IllegalArgumentException("maxLen must be between 1 and "
                                + ShizukuProtocol.MAX_TRANSFER_CHUNK + ": " + maxLen);
                    }
                    VirtualFileTransfer.PullSession session = pullSessions.get(id);
                    if (session == null) {
                        throw new IllegalArgumentException("unknown pull session: " + id);
                    }
                    byte[] chunk = session.read(maxLen);
                    reply.writeNoException();
                    reply.writeByteArray(chunk != null ? chunk : new byte[0]);
                    return;
                }
                case ShizukuProtocol.TX_FILE_PULL_FINISH: {
                    int id = data.readInt();
                    VirtualFileTransfer.PullSession session = pullSessions.remove(id);
                    if (session != null) session.close();
                    reply.writeNoException();
                    return;
                }
                case ShizukuProtocol.TX_FILE_SYNC_LIST: {
                    String path = data.readString();
                    if (!shell.checkPolicy(pkg, Capability.FILE_ACCESS,
                            "file transfer sync-list " + path)) {
                        throw new SecurityException("VirtualShizuku: denied by policy: "
                                + "file transfer sync-list " + path);
                    }
                    String[] entries = shell.fileTransfer().listTree(pkg, path);
                    reply.writeNoException();
                    reply.writeStringArray(entries);
                    return;
                }
                default:
                    throw new IllegalArgumentException("unknown transfer transaction: " + code);
            }
        } catch (Throwable t) {
            reply.writeException(asException(t));
        }
    }

    private static Exception asException(Throwable t) {
        if (t instanceof Exception) return (Exception) t;
        return new RuntimeException(t);
    }

    private UserServiceRegistry.Args parseUserServiceArgs(String pkg, Bundle args) {
        UserServiceRegistry.Args ua = new UserServiceRegistry.Args();
        ua.packageName = pkg;
        android.content.ComponentName component =
                args.getParcelable("shizuku:user-service-arg-component");
        if (component == null || component.getClassName() == null) return null;
        // The service component must belong to the calling virtual app,
        // matching the real Shizuku server's ownership check.
        if (component.getPackageName() != null && !component.getPackageName().equals(pkg)) {
            android.util.Log.w("VirtualShizuku", "UserService component package mismatch: "
                    + component.getPackageName() + " vs caller " + pkg);
            return null;
        }
        ua.className = component.getClassName();
        ua.tag = args.getString("shizuku:user-service-arg-tag");
        ua.versionCode = args.getInt("shizuku:user-service-arg-version-code", 0);
        ua.daemon = args.getBoolean("shizuku:user-service-arg-daemon", false);
        ua.noCreate = args.getBoolean("shizuku:user-service-arg-no-create", false);
        ua.remove = args.getBoolean("shizuku:user-service-remove", false);
        ua.processNameSuffix = args.getString("shizuku:user-service-arg-process-name");
        return ua;
    }

    private void sendUserServiceConnected(IBinder connection, IBinder service) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuServiceConnection");
            data.writeStrongBinder(service);
            connection.transact(1, data, null, FLAG_ONEWAY); // connected(IBinder)
        } catch (RemoteException ignored) {
        } finally {
            data.recycle();
        }
    }

    private void sendBindApplication(IBinder client, String pkg) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuApplication");
            Bundle bundle = new Bundle();
            bundle.putInt(ShizukuProtocol.KEY_REPLY_VERSION, ShizukuProtocol.SERVER_VERSION);
            bundle.putInt(ShizukuProtocol.KEY_REPLY_PATCH_VERSION, ShizukuProtocol.SERVER_PATCH_VERSION);
            bundle.putInt(ShizukuProtocol.KEY_REPLY_UID, ShizukuProtocol.VIRTUAL_SHELL_UID);
            bundle.putString(ShizukuProtocol.KEY_REPLY_SECONTEXT, ShizukuProtocol.SELINUX_CONTEXT);
            bundle.putBoolean(ShizukuProtocol.KEY_REPLY_PERMISSION_GRANTED, permissions.isGranted(pkg));
            bundle.putBoolean(ShizukuProtocol.KEY_REPLY_SHOULD_SHOW_RATIONALE, rationaleShown.contains(pkg));
            data.writeInt(1);
            bundle.writeToParcel(data, 0);
            client.transact(ShizukuProtocol.TX_APP_BIND_APPLICATION, data, null, FLAG_ONEWAY);
        } catch (RemoteException ignored) {
        } finally {
            data.recycle();
        }
    }

    /** In-memory permission store for bring-up; integration persists it. */
    public static final class InMemoryPermissionStore implements PermissionStore {
        private final Set<String> granted = new HashSet<>();
        private final Map<String, Boolean> unused = new HashMap<>();
        public boolean isGranted(String packageName) { return granted.contains(packageName); }
        public void setGranted(String packageName, boolean g) {
            if (g) granted.add(packageName); else granted.remove(packageName);
        }
    }
}

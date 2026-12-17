package top.niunaijun.blackboxa.virtualshizuku;

import android.app.Service;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.Build;
import android.util.Log;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import dalvik.system.DexClassLoader;
import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.integration.PixelBlackboxContainer;
import dev.injectadb.virtualshizuku.VirtualShell;
import dev.injectadb.virtualshizuku.agent.AgentCapabilities;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.NativeCore;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackboxa.virtualshizuku.debug.RemoteDebugDeviceBridge;

/**
 * Option 5 architecture: UserService code runs in a dedicated
 * {@code :vshizuku} process, not in the virtual app's process and not
 * with host identity. Privileged commands it execs are shadowed by PATH
 * shims that route back over a unix socket to the VirtualShell here,
 * policy-checked and audited; nothing reaches real system services.
 */
public class VirtualShizukuProcessService extends Service {
    private static final String TAG = "VirtualShizukuProc";
    public static final String SOCKET_NAME = "virtualshizuku-shell";
    private static final String CHANNEL_ID = "virtualshizuku_service";
    private static final String CHANNEL_NAME = "VirtualShizuku Service";
    private static final int NOTIFICATION_ID = 0x5653;
    public static final int TX_START_USER_SERVICE = 1;
    public static final int TX_DESTROY_USER_SERVICE = 2;
    /** Reserved Shizuku UserService transaction code (AIDL id 16777114 + 1). */
    private static final int USER_SERVICE_TRANSACTION_DESTROY = 16777115;

    private final Map<String, Object> running = new ConcurrentHashMap<>();
    private VirtualShell shell;
    private VirtualShizukuManager grants;

    private final Binder binder = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == TX_START_USER_SERVICE) {
                data.enforceInterface("dev.injectadb.VirtualShizukuProcess");
                Bundle args = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                IBinder serviceBinder = args != null ? startUserService(args) : null;
                reply.writeNoException();
                reply.writeInt(serviceBinder != null ? 1 : 0);
                if (serviceBinder != null) reply.writeStrongBinder(serviceBinder);
                return true;
            }
            if (code == TX_DESTROY_USER_SERVICE) {
                data.enforceInterface("dev.injectadb.VirtualShizukuProcess");
                Bundle args = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                Object existing = args != null ? running.remove(key(args)) : null;
                // Reply first: a UserService destroy() often calls
                // exitProcess(), which would otherwise kill this shared
                // process before the caller receives the reply.
                reply.writeNoException();
                if (existing instanceof IBinder) {
                    final IBinder serviceBinder = (IBinder) existing;
                    Thread destroyThread = new Thread(() -> {
                        try { Thread.sleep(250); } catch (InterruptedException ignored) {}
                        synchronized (running) {
                            if (!running.isEmpty()) {
                                // Shizuku gives each UserService its own
                                // process, so destroy()/exitProcess() there
                                // cannot kill another app's service. Here
                                // all services share :vshizuku; only deliver
                                // destroy when nothing else is running.
                                Log.i(TAG, "skip UserService destroy: another service is active");
                                return;
                            }
                            destroyUserService(serviceBinder);
                        }
                    }, "vshizuku-destroy");
                    destroyThread.setDaemon(true);
                    destroyThread.start();
                }
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    private static String key(Bundle args) {
        String tag = args.getString("tag");
        return args.getString("package") + "/"
                + (tag != null ? tag : args.getString("class"));
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    /** Start (or re-start) the dedicated foreground service from a host context. */
    public static void start(Context context) {
        try {
            Intent intent = new Intent(context, VirtualShizukuProcessService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable t) {
            Log.w(TAG, "start foreground service failed: " + t.getMessage());
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // The service is sticky so a killed :vshizuku process is restarted
        // without waiting for the next client bind.
        return START_STICKY;
    }

    private void startForegroundNotification() {
        try {
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (manager != null) {
                    NotificationChannel channel = new NotificationChannel(
                            CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW);
                    channel.setDescription(
                            "Keeps cross-app automation and VirtualShizuku commands available");
                    channel.setShowBadge(false);
                    channel.setSound(null, null);
                    channel.enableVibration(false);
                    manager.createNotificationChannel(channel);
                }
                Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID);
                builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle("VirtualShizuku")
                        .setContentText("Cross-app automation service is running")
                        .setOngoing(true)
                        .setAutoCancel(false);
                startForeground(NOTIFICATION_ID, builder.build());
            } else {
                Notification.Builder builder = new Notification.Builder(this);
                builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle("VirtualShizuku")
                        .setContentText("Cross-app automation service is running")
                        .setOngoing(true)
                        .setAutoCancel(false);
                startForeground(NOTIFICATION_ID, builder.build());
            }
        } catch (Throwable t) {
            Log.w(TAG, "startForeground failed: " + t.getMessage());
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        startForegroundNotification();
        VirtualDiagnostics.setSink(message ->
                Log.i("VShizukuDiag", "proc host " + message));
        VirtualDiagnostics.log("onCreate pkg=" + getPackageName()
                + " pid=" + android.os.Process.myPid()
                + " uid=" + android.os.Process.myUid()
                + " debuggable=" + ((getApplicationInfo().flags
                        & ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                + " apk=" + getApplicationInfo().sourceDir
                + " cacheDir=" + getCacheDir()
                + " filesDir=" + getFilesDir()
                + " bcoreClassLoader="
                + BEnvironment.class.getClassLoader());
        grants = VirtualShizukuManager.init(this);
        PolicyEngine policy = new PolicyEngine() {
            @Override public Decision check(String pkg, Capability cap, String detail) {
                return grants != null && grants.isGranted(pkg) ? Decision.ALLOW : Decision.DENY;
            }
            @Override public void audit(String pkg, Capability cap, String detail, Decision d) {
                Log.i("VirtualShizukuAudit", pkg + " " + cap + " " + d + " " + detail);
            }
        };
        AgentCapabilities agent = new AgentCapabilities(
                new RemoteDebugDeviceBridge(), policy, null);
        shell = new VirtualShell(new PixelBlackboxContainer(BlackBoxCore.get(), 0), policy, agent,
                new File(BEnvironment.getSystemDir(),
                        dev.injectadb.virtualshizuku.VirtualDeviceState.STATE_FILE_NAME));
        VirtualShellDefaults.seed(shell, this);
        installShims();
        configureExecEnvironment();
        VirtualDiagnostics.log("configureExecEnvironment systemDir="
                + BEnvironment.getSystemDir()
                + " virtualRoot=" + BEnvironment.getVirtualRoot()
                + " bcoreClassLoader=" + BEnvironment.class.getClassLoader());
        installExecHook();
        startSocketServer();
        Log.i(TAG, "dedicated VirtualShizuku process ready, pid=" + android.os.Process.myPid());
    }

    /**
     * The dedicated process owns PATH shims, but a UserService may supply its
     * own PATH (or call a shell with an explicit environment). The native
     * fork hook therefore prepends the shim directory and rewrites virtual
     * paths for every child the service starts.
     */
    private void configureExecEnvironment() {
        try {
            BEnvironment.load();
            File root = BEnvironment.getVirtualRoot();
            File tmp = new File(root, "data/local/tmp");
            tmp.mkdirs();
            File sdcard = BEnvironment.getExternalUserDir(0);
            sdcard.mkdirs();
            new File(sdcard, "Download").mkdirs();
            File shimDir = new File(getFilesDir(), "vshizuku-bin");
            android.system.Os.setenv("VSHIZUKU_VROOT", root.getAbsolutePath(), true);
            android.system.Os.setenv("VSHIZUKU_TMP_DIR", tmp.getAbsolutePath(), true);
            android.system.Os.setenv("VSHIZUKU_SDCARD_DIR", sdcard.getAbsolutePath(), true);
            android.system.Os.setenv("VSHIZUKU_SHIM_DIR", shimDir.getAbsolutePath(), true);
            android.system.Os.setenv("VSHIZUKU_APK",
                    getApplicationInfo().sourceDir, true);
        } catch (Throwable t) {
            Log.w(TAG, "exec environment setup failed: " + t.getMessage());
        }
    }

    private void installExecHook() {
        try {
            NativeCore.init(android.os.Build.VERSION.SDK_INT);
            NativeCore.hookProcessExec();
        } catch (Throwable t) {
            Log.w(TAG, "process exec hook failed: " + t.getMessage());
        }
    }

    /** PATH shims for privileged commands; everything else is untouched. */
    private void installShims() {
        try {
            File dir = new File(getFilesDir(), "vshizuku-bin");
            dir.mkdirs();
            String apk = getApplicationInfo().sourceDir;
            String nativeHelper = installNativeShimHelper();
            Set<String> commands = new LinkedHashSet<>();
            // Command handlers register themselves in CommandRouter; adding a
            // new VirtualCommand automatically installs its PATH shim.
            if (shell != null) commands.addAll(shell.supportedCommands());
            Collections.addAll(commands,
                    "screenrecord",
                    "ls", "cat", "stat", "mkdir", "rm", "rmdir", "mv", "cp",
                    "chmod", "readlink", "realpath", "find", "grep", "head",
                    "tail", "wc", "df", "du", "ps", "pidof", "kill", "uname",
                    "date", "sleep", "test", "[", "true", "false", "printf");
            for (String cmd : commands) {
                File shim = new File(dir, cmd);
                shim.delete();
                boolean linked = false;
                if (nativeHelper != null) {
                    try {
                        android.system.Os.symlink(nativeHelper, shim.getAbsolutePath());
                        linked = true;
                    } catch (Throwable ignored) {
                    }
                }
                if (!linked) {
                    try (FileWriter w = new FileWriter(shim)) {
                        w.write("#!/system/bin/sh\n"
                                + "exec /system/bin/app_process -cp " + apk + " /system/bin "
                                + "top.niunaijun.blackboxa.virtualshizuku.ShimMain "
                                + cmd + " \"$@\"\n");
                    }
                    shim.setExecutable(true, false);
                }
            }
            android.system.Os.setenv("PATH",
                    dir.getAbsolutePath() + ":" + System.getenv("PATH"), true);
            try {
                String logDir = new File(
                        top.niunaijun.blackbox.core.env.BEnvironment.getSystemDir(),
                        "debug_logs").getAbsolutePath();
                android.system.Os.setenv("VSHIZUKU_LOG_DIR", logDir, true);
            } catch (Throwable ignored) {
            }
            Log.i(TAG, "shims installed in " + dir);
        } catch (Throwable t) {
            Log.w(TAG, "shim install failed: " + t.getMessage());
        }
    }

    /**
     * Extract the tiny syscall-only helper from assets and verify the kernel
     * allows executing it. Falling back to the app_process shims keeps
     * compatibility, but the helper cuts each command from ~700ms to a few ms.
     */
    private String installNativeShimHelper() {
        String[] abis = Build.SUPPORTED_ABIS;
        File dir = new File(getFilesDir(), "vshizuku-shim-native");
        dir.mkdirs();
        for (String abi : abis) {
            if (abi == null) continue;
            File outFile = new File(dir, "vshizuku-shim");
            try (InputStream in = getAssets().open("vshizuku-shim/" + abi + "/vshizuku-shim");
                 FileOutputStream out = new FileOutputStream(outFile)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } catch (Throwable t) {
                continue;
            }
            try {
                android.system.Os.chmod(outFile.getAbsolutePath(), 0755);
            } catch (Throwable ignored) {
                outFile.setExecutable(true, false);
            }
            Process probe = null;
            try {
                probe = new ProcessBuilder(outFile.getAbsolutePath(), "--selftest")
                        .redirectErrorStream(true).start();
                boolean finished = probe.waitFor(2, TimeUnit.SECONDS);
                int exit = finished ? probe.exitValue() : -1;
                if (finished && exit == 0) {
                    Log.i(TAG, "native shim helper ready for " + abi);
                    return outFile.getAbsolutePath();
                }
                Log.w(TAG, "native shim selftest failed for " + abi + " exit=" + exit);
            } catch (Throwable t) {
                Log.w(TAG, "native shim selftest error for " + abi + ": " + t);
            } finally {
                if (probe != null) {
                    try { probe.destroyForcibly(); } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    /** Shim requests: first line package, second line command; reply stdout then exit code line. */
    private void startSocketServer() {
        new Thread(() -> {
            try (LocalServerSocket server = new LocalServerSocket(SOCKET_NAME)) {
                while (true) {
                    LocalSocket socket = server.accept();
                    new Thread(() -> handleShim(socket)).start();
                }
            } catch (Throwable t) {
                Log.w(TAG, "socket server failed: " + t.getMessage());
            }
        }, "vshizuku-shell-server").start();
    }

    private void handleShim(LocalSocket socket) {
        try (DataInputStream in = new DataInputStream(socket.getInputStream());
             DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {
            // The abstract socket is reachable from other processes on the
            // device. Only our own app uid (the UserService shim processes
            // inherit it) may issue commands.
            try {
                android.net.Credentials credentials = socket.getPeerCredentials();
                if (credentials != null
                        && credentials.getUid() != android.os.Process.myUid()) {
                    Log.w(TAG, "rejected shim connection from uid "
                            + credentials.getUid());
                    return;
                }
            } catch (Throwable ignored) {
            }
            byte[] pkgBytes = readFrame(in, 4096);
            byte[] cwdBytes = readFrame(in, 4096);
            int argc = in.readInt();
            if (argc < 0 || argc > 1024) throw new IllegalArgumentException("bad argc " + argc);
            String[] argv = new String[argc];
            for (int i = 0; i < argc; i++) {
                argv[i] = new String(readFrame(in, 1024 * 1024), StandardCharsets.UTF_8);
            }
            byte[] stdin = readFrame(in, 16 * 1024 * 1024);
            String pkg = new String(pkgBytes, StandardCharsets.UTF_8);
            String cwd = new String(cwdBytes, StandardCharsets.UTF_8);
            dev.injectadb.api.ShellCommandHandler.ShellResult result = shell.executeArgs(
                    pkg != null && !pkg.isEmpty() ? pkg : "unknown",
                    argv, stdin, cwd != null && !cwd.isEmpty() ? cwd : null);
            byte[] stdout = result.stdoutBytes;
            byte[] stderr = result.stderrBytes;
            out.writeInt(stdout.length);
            out.write(stdout);
            out.writeInt(stderr.length);
            out.write(stderr);
            out.writeInt(result.exitCode);
            out.flush();
        } catch (Throwable t) {
            Log.w(TAG, "shim handle failed: " + t.getMessage());
        } finally {
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }

    private static byte[] readFrame(DataInputStream in, int max) throws Exception {
        int length = in.readInt();
        if (length < 0 || length > max) throw new IllegalArgumentException("bad frame " + length);
        byte[] data = new byte[length];
        in.readFully(data);
        return data;
    }

    private static void makeNativeLibsExecutable(String dir) {
        if (dir == null || dir.isEmpty()) return;
        try {
            File nativeDir = new File(dir);
            File[] children = nativeDir.listFiles();
            if (children == null) return;
            for (File f : children) {
                if (f.isFile() && f.getName().endsWith(".so")) {
                    // Existing virtual installs were extracted by older
                    // builds without the execute bit. Native helpers such
                    // as GKD's libprivkitstarter.so are exec'd directly.
                    try {
                        android.system.Os.chmod(f.getAbsolutePath(), 0755);
                    } catch (Throwable ignored) {
                        f.setExecutable(true, false);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private IBinder startUserService(Bundle args) {
        String pkg = args.getString("package");
        String className = args.getString("class");
        if (pkg == null || className == null) {
            Log.w(TAG, "startUserService missing package/class");
            return null;
        }
        try {
            try { android.system.Os.setenv("VSHIZUKU_PACKAGE", pkg, true); } catch (Throwable ignored) {}
            Object existing = running.get(key(args));
            if (existing instanceof IBinder) {
                IBinder binder = (IBinder) existing;
                if (binder.pingBinder()) return binder;
                running.remove(key(args));
            }

            ApplicationInfo info = BlackBoxCore.getBPackageManager()
                    .getApplicationInfo(pkg, 0, 0);
            if (info == null) {
                Log.w(TAG, "no application info for " + pkg);
                return null;
            }
            makeNativeLibsExecutable(info.nativeLibraryDir);
            File optimized = new File(getCodeCacheDir(), "vshizuku-" + pkg);
            optimized.mkdirs();
            // Keep host app classes out of this loader. The default parent
            // (the host ProcessService/system class loader) contains the
            // minified engine classes; R8-shortened app classes such as
            // q0.a/pg.c then resolve parent-first to unrelated host classes
            // and ART rejects the app's methods with VerifyError. Parent to
            // the boot class loader so only framework + the app APK are
            // visible, like a fresh shell-uid process.
            ClassLoader parentLoader = ClassLoader.getSystemClassLoader().getParent();
            if (parentLoader == null) parentLoader = ClassLoader.getSystemClassLoader();
            DexClassLoader loader = new DexClassLoader(info.sourceDir,
                    optimized.getAbsolutePath(), info.nativeLibraryDir,
                    parentLoader);
            Class<?> clazz = Class.forName(className, true, loader);
            Context serviceContext = new ContextWrapper(this) {
                @Override public String getPackageName() { return pkg; }
                @Override public ClassLoader getClassLoader() { return loader; }
                @Override public ApplicationInfo getApplicationInfo() { return info; }
            };
            Object instance;
            try {
                instance = clazz.getDeclaredConstructor(Context.class).newInstance(serviceContext);
            } catch (NoSuchMethodException e) {
                instance = clazz.getDeclaredConstructor().newInstance();
            }
            IBinder serviceBinder = null;
            if (instance instanceof IBinder) serviceBinder = (IBinder) instance;
            else if (instance instanceof android.os.IInterface) {
                serviceBinder = ((android.os.IInterface) instance).asBinder();
            }
            if (serviceBinder != null) {
                synchronized (running) {
                    running.put(key(args), serviceBinder);
                }
            }
            Log.i(TAG, "addUserService " + pkg + " " + className + " in dedicated process -> "
                    + (serviceBinder != null ? "started" : "no binder"));
            return serviceBinder;
        } catch (Throwable t) {
            Log.w(TAG, "startUserService failed " + pkg + " " + className + ": " + t);
            return null;
        }
    }

    private static void destroyUserService(IBinder service) {
        if (service == null || !service.pingBinder()) return;
        Parcel data = Parcel.obtain();
        try {
            String descriptor = service.getInterfaceDescriptor();
            if (descriptor != null) data.writeInterfaceToken(descriptor);
            service.transact(USER_SERVICE_TRANSACTION_DESTROY, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable t) {
            Log.w(TAG, "destroy user service binder failed: " + t.getMessage());
        } finally {
            data.recycle();
        }
    }
}

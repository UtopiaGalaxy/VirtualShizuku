package dev.injectadb.virtualshizuku.userservice;

import java.util.HashMap;
import java.util.Map;

/**
 * Step 7: UserService simulation registry.
 *
 * Real Shizuku starts the app's service class in a shell-uid process.
 * VirtualShizuku cannot create a shell process; instead the integration
 * layer loads the class inside a container process (same virtual identity
 * rules as any virtual app code) and hands its binder back through the
 * IShizukuServiceConnection.connected callback. The app sees the same
 * bind/unbind/destroy lifecycle; the code runs with virtual-shell
 * capabilities only through the InjectADB bus, policy-gated.
 */
public final class UserServiceRegistry {

    public static final class Args {
        public String packageName;
        public String className;
        public String tag;
        public int versionCode;
        public boolean daemon;
        public boolean noCreate;
        public boolean remove;
        public String processNameSuffix;
    }

    /** Loads and instantiates a UserService class in a container process. */
    public interface Host {
        /** Returns an opaque binder handle, or null on failure. */
        Object start(Args args) throws Exception;
        void destroy(Args args, Object binder);
    }

    private static final class Entry {
        Args args;
        Object binder;
    }

    private final Host host;
    private final Map<String, Entry> entries = new HashMap<>();

    public UserServiceRegistry(Host host) {
        this.host = host;
    }

    private String key(Args args) {
        return args.packageName + "/" + (args.tag != null ? args.tag : args.className);
    }

    /**
     * addUserService semantics: returns the running service version, or -1
     * if not running and noCreate was set / start failed. On success the
     * caller delivers {@link #binderFor} via the connection callback.
     */
    public synchronized int add(Args args) {
        Entry existing = entries.get(key(args));
        if (existing != null) return existing.args.versionCode;
        if (args.noCreate) return -1;
        try {
            Object binder = host.start(args);
            if (binder == null) return -1;
            Entry e = new Entry();
            e.args = args;
            e.binder = binder;
            entries.put(key(args), e);
            return args.versionCode;
        } catch (Exception e) {
            return -1;
        }
    }

    public synchronized Object binderFor(Args args) {
        Entry e = entries.get(key(args));
        return e != null ? e.binder : null;
    }

    /**
     * removeUserService: unbind by default; destroy only when the client
     * explicitly asks to remove. The daemon flag controls what happens when
     * the last client process dies, not whether an explicit unbind kills
     * the service, so do not tear down a singleton service on remove=false.
     */
    public synchronized int remove(Args args) {
        Entry e = entries.get(key(args));
        if (e == null) return -1;
        if (args.remove) {
            entries.remove(key(args));
            host.destroy(e.args, e.binder);
        }
        return e.args.versionCode;
    }

    public synchronized int runningCount() {
        return entries.size();
    }
}

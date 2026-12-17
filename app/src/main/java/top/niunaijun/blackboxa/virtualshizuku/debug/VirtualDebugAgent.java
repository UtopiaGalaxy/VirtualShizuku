package top.niunaijun.blackboxa.virtualshizuku.debug;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Base64;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.utils.VirtualDebugLog;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.virtualshizuku.debug.DebugAgentRegistry;

/**
 * Injected into each virtual app process. It owns the target app's real view
 * hierarchy and exposes a tiny length-prefixed debug socket to the :vshizuku
 * broker. Screen/UI-tree/input commands stay container-local; nothing needs
 * host shell permissions.
 */
public final class VirtualDebugAgent {
    private static final String TAG = "VirtualDebugAgent";
    private static final String DIR_NAME = "vshizuku-debug";
    private static final String AGENTS_DIR = "agents";
    private static final String AGENT_SUFFIX = ".agent";

    private static final Object LOCK = new Object();
    private static boolean started;
    private static String sPackage;
    private static String sSocketName;
    private static Application sApp;
    private static volatile Activity resumedActivity;
    private static volatile boolean sActive;
    private static volatile String sLastIdentity;
    private static volatile File sAgentFile;
    private static boolean sRegisteredLogged;

    private VirtualDebugAgent() {}

    public static void onActivityResumed(Activity activity) {
        if (activity == null) return;
        VirtualDiagnostics.log("onActivityResumed pkg=" + sPackage
                + " pid=" + Process.myPid() + " activity=" + activity.getClass().getName());
        resumedActivity = activity;
        sActive = true;
        refreshAgent(true);
    }

    public static void start(String packageName, String processName, Application application) {
        if (packageName == null || application == null) return;
        synchronized (LOCK) {
            if (started) return;
            started = true;
            sPackage = packageName;
            sApp = application;
            try {
            VirtualDebugLog.configure(packageName,
                        new File(BEnvironment.getSystemDir(), "debug_logs"));
                VirtualDiagnostics.log("start pkg=" + packageName
                        + " process=" + processName
                        + " pid=" + Process.myPid() + " uid=" + Process.myUid()
                        + " debuggable=" + ((application.getApplicationInfo().flags
                                & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                        + " systemDir=" + BEnvironment.getSystemDir()
                        + " appCache=" + application.getCacheDir()
                        + " appFiles=" + application.getFilesDir()
                        + " bcoreLoader=" + BEnvironment.class.getClassLoader());
            } catch (Throwable t) {
                VirtualDiagnostics.log("start path log failed: " + t);
            }
            try {
                String nativeDir = application.getApplicationInfo().nativeLibraryDir;
                if (nativeDir != null) {
                    File[] libs = new File(nativeDir).listFiles();
                    if (libs != null) {
                        for (File lib : libs) {
                            if (lib.isFile() && lib.getName().endsWith(".so")) {
                                try {
                                    android.system.Os.chmod(lib.getAbsolutePath(), 0755);
                                } catch (Throwable ignored) {
                                    lib.setExecutable(true, false);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            sSocketName = "virtualshizuku-debug-" + Integer.toHexString(packageName.hashCode())
                    + "-" + Process.myPid();
            File agentDir = new File(new File(BEnvironment.getSystemDir(), DIR_NAME), AGENTS_DIR);
            sAgentFile = new File(agentDir, Process.myPid() + AGENT_SUFFIX);
            try {
                final LocalServerSocket server = new LocalServerSocket(sSocketName);
                VirtualDiagnostics.log("socket server created name=" + sSocketName
                        + " pid=" + Process.myPid());
                Thread thread = new Thread(() -> serve(server), "vshizuku-debug-agent");
                thread.setDaemon(true);
                thread.start();
            } catch (Throwable t) {
                VirtualDiagnostics.log("socket server failed name=" + sSocketName
                        + " error=" + t);
                Log.w(TAG, "debug socket unavailable: " + t);
            }
            // Register an inactive entry immediately so a target can be
            // resolved by package before the first activity resumes.
            refreshAgent(true);
            application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity a, Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityResumed(Activity a) {
                    resumedActivity = a;
                    sActive = true;
                    refreshAgent(true);
                }
                @Override public void onActivityPaused(Activity a) {
                    if (a == resumedActivity) {
                        sActive = false;
                        refreshAgent(true);
                    }
                }
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {
                    if (resumedActivity == a) {
                        resumedActivity = null;
                        sActive = false;
                        refreshAgent(true);
                    }
                }
            });
            // Some container builds do not dispatch Application lifecycle
            // callbacks to virtual activities. Poll the live view roots so an
            // activity is discovered and its agent entry stays registered.
            Thread foregroundPoller = new Thread(new Runnable() {
                @Override public void run() {
                    while (true) {
                        try {
                            refreshAgent(false);
                            Thread.sleep(100);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "vshizuku-debug-foreground");
            foregroundPoller.setDaemon(true);
            foregroundPoller.start();
            Log.i(TAG, "debug agent started for " + packageName + " pid=" + Process.myPid());
        }
    }

    private static Activity activityFromViews() {
        for (View root : rootViews()) {
            Activity activity = unwrapActivity(root.getContext());
            if (activity != null && !activity.isFinishing()) return activity;
        }
        return null;
    }

    private static Activity unwrapActivity(Context context) {
        Context current = context;
        while (current != null) {
            if (current instanceof Activity) return (Activity) current;
            if (!(current instanceof ContextWrapper)) break;
            Context base = ((ContextWrapper) current).getBaseContext();
            if (base == current) break;
            current = base;
        }
        return null;
    }

    private static void refreshAgent(boolean force) {
        synchronized (LOCK) {
            Activity activity = resumedActivity;
            boolean discovered = false;
            if (activity == null || activity.isFinishing()) {
                activity = activityFromViews();
                if (activity != null) {
                    resumedActivity = activity;
                    sActive = true;
                    discovered = true;
                } else {
                    if (sActive) {
                        sActive = false;
                        force = true;
                    }
                }
            }
            String pkg = sPackage;
            String socket = sSocketName;
            File file = sAgentFile;
            if (pkg == null || socket == null || file == null) return;
            String identity = pkg + " " + Process.myPid() + " " + socket
                    + " " + (sActive ? "1" : "0");
            if (!force && !discovered && identity.equals(sLastIdentity) && file.isFile()) {
                return;
            }
            long now = System.currentTimeMillis();
            DebugAgentRegistry.Entry entry = new DebugAgentRegistry.Entry(
                    pkg, Process.myPid(), socket, sActive, now);
            String line = DebugAgentRegistry.format(entry) + "\n";
            try {
                File dir = file.getParentFile();
                if (dir != null && !dir.exists()) dir.mkdirs();
                File tmp = new File(dir, file.getName() + "." + Process.myPid() + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(line.getBytes(StandardCharsets.UTF_8));
                }
                boolean renamed = tmp.renameTo(file);
                if (!renamed) {
                    try (FileOutputStream fos = new FileOutputStream(file)) {
                        fos.write(line.getBytes(StandardCharsets.UTF_8));
                    }
                    tmp.delete();
                }
                sLastIdentity = identity;
                VirtualDiagnostics.log("agent registered pkg=" + pkg
                        + " pid=" + Process.myPid()
                        + " active=" + sActive
                        + " file=" + file.getAbsolutePath()
                        + " renamed=" + renamed);
                if (!sRegisteredLogged) {
                    sRegisteredLogged = true;
                    Log.i(TAG, "agent registered " + pkg + " pid=" + Process.myPid()
                            + " active=" + sActive);
                }
            } catch (Throwable t) {
                VirtualDiagnostics.log("agent register failed pkg=" + pkg
                        + " pid=" + Process.myPid() + " error=" + t);
                if (!sRegisteredLogged) {
                    sRegisteredLogged = true;
                    Log.w(TAG, "agent register failed: " + t);
                }
            }
        }
    }

    private static void serve(LocalServerSocket server) {
        while (true) {
            try (LocalSocket client = server.accept()) {
                try (DataInputStream in = new DataInputStream(client.getInputStream());
                     DataOutputStream out = new DataOutputStream(client.getOutputStream())) {
                    String cmd = in.readUTF();
                    byte[] result = handle(cmd);
                    out.writeBoolean(result != null);
                    if (result != null) {
                        out.writeInt(result.length);
                        out.write(result);
                    }
                    out.flush();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static byte[] handle(String cmd) {
        try {
            if (cmd.equals("PING")) return new byte[0];
            if (cmd.equals("SIZE")) {
                int[] size = runOnMain(() -> {
                    android.util.DisplayMetrics dm = sApp != null
                            ? sApp.getResources().getDisplayMetrics()
                            : android.content.res.Resources.getSystem().getDisplayMetrics();
                    return new int[]{dm.widthPixels, dm.heightPixels};
                });
                return (size[0] + " " + size[1]).getBytes(StandardCharsets.UTF_8);
            }
            if (cmd.equals("UI")) {
                String xml = runOnMain(() -> uiTree());
                return xml != null ? xml.getBytes(StandardCharsets.UTF_8) : null;
            }
            if (cmd.equals("SCREEN")) {
                return runOnMain(() -> screenshot());
            }
            if (cmd.startsWith("TAP ")) {
                String[] p = cmd.split(" ");
                int x = Integer.parseInt(p[1]), y = Integer.parseInt(p[2]);
                Boolean ok = runOnMain(() -> tap(x, y));
                return ok ? new byte[0] : null;
            }
            if (cmd.startsWith("SWIPE ")) {
                String[] p = cmd.split(" ");
                int x1 = Integer.parseInt(p[1]), y1 = Integer.parseInt(p[2]);
                int x2 = Integer.parseInt(p[3]), y2 = Integer.parseInt(p[4]);
                int dur = p.length > 5 ? Integer.parseInt(p[5]) : 300;
                Boolean ok = runOnMain(() -> swipe(x1, y1, x2, y2, dur));
                return ok ? new byte[0] : null;
            }
            if (cmd.startsWith("KEY ")) {
                int code = Integer.parseInt(cmd.substring(4).trim());
                Boolean ok = runOnMain(() -> key(code));
                return ok ? new byte[0] : null;
            }
            if (cmd.startsWith("TEXT ")) {
                String text = new String(Base64.decode(cmd.substring(5), Base64.DEFAULT),
                        StandardCharsets.UTF_8);
                Boolean ok = runOnMain(() -> text(text));
                return ok ? new byte[0] : null;
            }
        } catch (Throwable t) {
            return null;
        }
        return null;
    }

    private interface MainCall<T> { T call() throws Exception; }

    private static <T> T runOnMain(MainCall<T> call) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return call.call();
        final AtomicReference<T> ref = new AtomicReference<>();
        final AtomicReference<Exception> err = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try { ref.set(call.call()); }
            catch (Exception e) { err.set(e); }
            finally { latch.countDown(); }
        });
        if (!latch.await(3, TimeUnit.SECONDS)) return null;
        if (err.get() != null) throw err.get();
        return ref.get();
    }

    private static List<View> rootViews() {
        Set<View> views = new LinkedHashSet<>();
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Method getInstance = wmg.getMethod("getInstance");
            Object global = getInstance.invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object list = f.get(global);
            if (list instanceof List) {
                for (Object o : (List<?>) list) {
                    if (o instanceof View && ((View) o).isShown()) views.add((View) o);
                }
            }
        } catch (Throwable ignored) {
        }
        Activity a = resumedActivity;
        if (a != null && a.getWindow() != null) {
            View decor = a.getWindow().getDecorView();
            if (decor != null && decor.isShown()) views.add(decor);
        }
        return new ArrayList<>(views);
    }

    private static String uiTree() {
        List<View> roots = rootViews();
        if (roots.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n");
        sb.append("<hierarchy rotation=\"0\">");
        int[] index = new int[]{0};
        for (View root : roots) appendNode(sb, root, index, 0, 0);
        sb.append("</hierarchy>");
        return sb.toString();
    }

    private static void appendNode(StringBuilder sb, View v, int[] index, int depth, int nodes) {
        if (v.getVisibility() != View.VISIBLE || nodes > 6000) return;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        int l = loc[0], t = loc[1], r = l + v.getWidth(), b = t + v.getHeight();
        String text = "";
        String desc = "";
        char[] password = {'f'};
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            CharSequence cs = tv.getText();
            if (cs != null) text = cs.toString();
            if (v instanceof EditText) {
                int inputType = ((EditText) v).getInputType();
                boolean secret = (inputType & android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0
                        || (inputType & android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) != 0
                        || (inputType & android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) != 0;
                if (secret) {
                    text = "";
                    password[0] = 't';
                }
            }
            CharSequence d = tv.getContentDescription();
            if (d != null) desc = d.toString();
        } else if (v.getContentDescription() != null) {
            desc = v.getContentDescription().toString();
        }
        String id = "";
        if (v.getId() != View.NO_ID) {
            try { id = v.getResources().getResourceName(v.getId()); }
            catch (Throwable ignored) {}
        }
        sb.append("<node index=\"").append(index[0]++).append("\"")
          .append(" text=\"").append(escape(text)).append("\"")
          .append(" resource-id=\"").append(escape(id)).append("\"")
          .append(" class=\"").append(escape(v.getClass().getName())).append("\"")
          .append(" package=\"").append(escape(v.getContext().getPackageName())).append("\"")
          .append(" content-desc=\"").append(escape(desc)).append("\"")
          .append(" checkable=\"").append(v instanceof android.widget.Checkable).append("\"")
          .append(" checked=\"").append(v instanceof android.widget.Checkable
                  && ((android.widget.Checkable) v).isChecked()).append("\"")
          .append(" clickable=\"").append(v.isClickable()).append("\"")
          .append(" enabled=\"").append(v.isEnabled()).append("\"")
          .append(" focusable=\"").append(v.isFocusable()).append("\"")
          .append(" focused=\"").append(v.isFocused()).append("\"")
          .append(" scrollable=\"").append(v instanceof android.widget.ScrollView
                  || v instanceof android.widget.ListView
                  || v instanceof android.widget.HorizontalScrollView).append("\"")
          .append(" long-clickable=\"").append(v.isLongClickable()).append("\"")
          .append(" password=\"").append(password[0] == 't').append("\"")
          .append(" selected=\"").append(v.isSelected()).append("\"")
          .append(" bounds=\"[").append(l).append(",").append(t).append("][")
          .append(r).append(",").append(b).append("]\">");
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                appendNode(sb, group.getChildAt(i), index, depth + 1, nodes + 1);
            }
        }
        sb.append("</node>");
        if (depth == 0) sb.append("\n");
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static byte[] screenshot() {
        Activity a = resumedActivity;
        if (a != null && a.getWindow() != null
                && (a.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
            return null;
        }
        int w = 0, h = 0;
        if (a != null) {
            android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
            w = dm.widthPixels;
            h = dm.heightPixels;
        }
        if (w <= 0 || h <= 0) return null;
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(Color.BLACK);
        for (View root : rootViews()) {
            int[] loc = new int[2];
            root.getLocationOnScreen(loc);
            canvas.save();
            canvas.translate(loc[0], loc[1]);
            root.draw(canvas);
            canvas.restore();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        bitmap.recycle();
        return out.toByteArray();
    }

    private static View touchTarget(int x, int y) {
        List<View> roots = rootViews();
        for (int i = roots.size() - 1; i >= 0; i--) {
            View root = roots.get(i);
            int[] loc = new int[2];
            root.getLocationOnScreen(loc);
            if (x >= loc[0] && x < loc[0] + root.getWidth()
                    && y >= loc[1] && y < loc[1] + root.getHeight()) return root;
        }
        Activity a = resumedActivity;
        return a != null && a.getWindow() != null ? a.getWindow().getDecorView() : null;
    }

    private static boolean tap(int x, int y) {
        View target = touchTarget(x, y);
        if (target == null) return false;
        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        float lx = x - loc[0], ly = y - loc[1];
        long now = android.os.SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, lx, ly, 0);
        MotionEvent up = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, lx, ly, 0);
        try {
            target.dispatchTouchEvent(down);
            target.dispatchTouchEvent(up);
            return true;
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    private static boolean swipe(int x1, int y1, int x2, int y2, int dur) {
        View target = touchTarget(x1, y1);
        if (target == null) return false;
        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        long downTime = android.os.SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN,
                x1 - loc[0], y1 - loc[1], 0);
        target.dispatchTouchEvent(down);
        down.recycle();
        int steps = Math.max(2, Math.min(30, dur / 20));
        for (int i = 1; i <= steps; i++) {
            float f = i / (float) steps;
            long t = downTime + (long) (dur * f);
            MotionEvent move = MotionEvent.obtain(downTime, t, MotionEvent.ACTION_MOVE,
                    (x1 + (x2 - x1) * f) - loc[0], (y1 + (y2 - y1) * f) - loc[1], 0);
            target.dispatchTouchEvent(move);
            move.recycle();
        }
        long upTime = downTime + dur;
        MotionEvent up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP,
                x2 - loc[0], y2 - loc[1], 0);
        target.dispatchTouchEvent(up);
        up.recycle();
        return true;
    }

    private static boolean key(int keyCode) {
        List<View> roots = rootViews();
        View target = roots.isEmpty() ? null : roots.get(roots.size() - 1);
        if (target == null) return false;
        long now = android.os.SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0);
        KeyEvent up = new KeyEvent(now, now + 30, KeyEvent.ACTION_UP, keyCode, 0);
        target.dispatchKeyEvent(down);
        target.dispatchKeyEvent(up);
        return true;
    }

    private static boolean text(String text) {
        List<View> roots = rootViews();
        for (int i = roots.size() - 1; i >= 0; i--) {
            View focused = roots.get(i).findFocus();
            if (focused instanceof EditText) {
                EditText edit = (EditText) focused;
                android.text.Editable editable = edit.getText();
                if (editable != null) {
                    editable.append(text);
                    return true;
                }
            }
        }
        return false;
    }
}

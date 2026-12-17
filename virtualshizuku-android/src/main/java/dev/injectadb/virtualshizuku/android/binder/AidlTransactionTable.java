package dev.injectadb.virtualshizuku.android.binder;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves AIDL transaction codes to framework interface methods at runtime.
 *
 * <p>Code numbers differ between Android releases and AIDL interfaces declare
 * them as generated {@code Stub.TRANSACTION_*} constants. We read those
 * constants through reflection instead of hardcoding a per-version table.
 * Any failure (hidden API block, missing class, ambiguous overload) returns
 * {@code null} and callers must fail closed.</p>
 */
public final class AidlTransactionTable {
    private static final String TRANSACTION_PREFIX = "TRANSACTION_";
    private static final ConcurrentHashMap<String, Map<Integer, Entry>> CACHE =
            new ConcurrentHashMap<>();

    public static final class Entry {
        public final String methodName;
        public final Method method;
        public final Class<?> interfaceClass;

        private Entry(String methodName, Method method, Class<?> interfaceClass) {
            this.methodName = methodName;
            this.method = method;
            this.interfaceClass = interfaceClass;
        }
    }

    private AidlTransactionTable() {}

    public static Entry resolve(String descriptor, int code) {
        if (descriptor == null || descriptor.isEmpty()) return null;
        Map<Integer, Entry> table = CACHE.get(descriptor);
        if (table == null) {
            table = build(descriptor);
            Map<Integer, Entry> raced = CACHE.putIfAbsent(descriptor, table);
            if (raced != null) table = raced;
        }
        return table.get(code);
    }

    public static String methodNameForCode(String descriptor, int code) {
        Entry entry = resolve(descriptor, code);
        return entry != null ? entry.methodName : null;
    }

    private static Map<Integer, Entry> build(String descriptor) {
        try {
            Class<?> iface = Class.forName(descriptor);
            Class<?> stub = Class.forName(descriptor + "$Stub");
            Map<Integer, Entry> result = new HashMap<>();
            for (Field field : stub.getDeclaredFields()) {
                if (field.getType() != int.class) continue;
                String fieldName = field.getName();
                if (!fieldName.startsWith(TRANSACTION_PREFIX)) continue;
                String methodName = methodName(fieldName);
                if (methodName == null) continue;
                field.setAccessible(true);
                int code = field.getInt(null);
                if (result.containsKey(code)) {
                    // Duplicate field values are not expected; treat as
                    // ambiguous rather than guessing.
                    result.put(code, null);
                    continue;
                }
                Method method = uniqueMethod(iface, methodName);
                if (method != null) {
                    result.put(code, new Entry(methodName, method, iface));
                }
            }
            return Collections.unmodifiableMap(result);
        } catch (Throwable ignored) {
            return Collections.emptyMap();
        }
    }

    private static String methodName(String fieldName) {
        String suffix = fieldName.substring(TRANSACTION_PREFIX.length());
        if (suffix.isEmpty()) return null;
        int underscore = suffix.lastIndexOf('_');
        if (underscore > 0 && isDigits(suffix.substring(underscore + 1))) {
            suffix = suffix.substring(0, underscore);
        }
        return suffix.isEmpty() ? null : suffix;
    }

    private static boolean isDigits(String value) {
        if (value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) return false;
        }
        return true;
    }

    private static Method uniqueMethod(Class<?> iface, String name) {
        Method found = null;
        try {
            for (Method method : iface.getMethods()) {
                if (!method.getName().equals(name)) continue;
                if (found != null) return null;
                found = method;
            }
        } catch (Throwable ignored) {
            return null;
        }
        return found;
    }
}

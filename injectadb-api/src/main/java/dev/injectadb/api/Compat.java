package dev.injectadb.api;

import java.util.Map;

/**
 * Java 8 API shims so VirtualShizuku runs on Android 6 (API 23), matching
 * the lowest Android version Shizuku-based apps target. String.join is
 * API 26 and Map.getOrDefault/forEach are API 24 on Android.
 */
public final class Compat {
    private Compat() {}

    public static String join(String separator, String[] parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(separator);
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    public static <K, V> V getOrDefault(Map<K, V> map, K key, V fallback) {
        V value = map.get(key);
        return value != null ? value : fallback;
    }
}

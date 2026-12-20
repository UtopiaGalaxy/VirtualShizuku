package dev.injectadb.virtualshizuku.service;

import dev.injectadb.api.VirtualContainer;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-package virtual clipboard. The container owns persistence (PixelBox's
 * Bcore {@code VirtualClipboard}); containers that only implement the legacy
 * surface keep the text in a process-local fallback map so pure-Java shells
 * and tests still behave consistently.
 */
public final class VirtualClipboardService {
    private final VirtualContainer container;
    private final Map<String, String> memory = new ConcurrentHashMap<>();

    public VirtualClipboardService(VirtualContainer container) {
        this.container = container;
    }

    /** Current clipboard text for the requesting package (empty when unset). */
    public String get(String requestingPackage) {
        String key = key(requestingPackage);
        String fromContainer = container != null
                ? container.getClipboardText(key) : null;
        if (fromContainer != null) {
            memory.put(key, fromContainer);
            return fromContainer;
        }
        String cached = memory.get(key);
        return cached != null ? cached : "";
    }

    /** Store clipboard text; an empty/null value clears it. */
    public boolean set(String requestingPackage, String text) {
        String key = key(requestingPackage);
        String value = text == null ? "" : text;
        if (container != null && container.setClipboardText(key, value)) {
            memory.put(key, value);
            return true;
        }
        // A container that can read clipboard state but refused this write is
        // a real failure. Containers implementing only the defaults return
        // null from getClipboardText and fall back to the in-memory store.
        String existing = container != null ? container.getClipboardText(key) : null;
        if (existing != null) {
            return false;
        }
        memory.put(key, value);
        return true;
    }

    public void clear(String requestingPackage) {
        set(requestingPackage, "");
    }

    public boolean has(String requestingPackage) {
        String text = get(requestingPackage);
        return text != null && !text.isEmpty();
    }

    private static String key(String requestingPackage) {
        return requestingPackage == null ? "" : requestingPackage;
    }

    /**
     * Extract the first textual payload from an Android (or test-fake)
     * ClipData using reflection so the pure-Java service does not import
     * Android classes: text, URI, intent data, then HTML text.
     */
    public static String textOf(Object clipData) {
        if (clipData == null) return "";
        if (clipData instanceof String) return (String) clipData;
        try {
            Object item = firstItem(clipData);
            if (item == null) return "";
            Object text = invoke(item, "getText", null, null);
            if (text != null) return text.toString();
            Object uri = invoke(item, "getUri", null, null);
            if (uri != null) return uri.toString();
            Object intent = invoke(item, "getIntent", null, null);
            if (intent != null) {
                Object data = invoke(intent, "getDataString", null, null);
                if (data != null) return data.toString();
                Object intentUri = invoke(intent, "getData", null, null);
                if (intentUri != null) return intentUri.toString();
            }
            Object html = invoke(item, "getHtmlText", null, null);
            if (html != null) return html.toString();
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static Object firstItem(Object clipData) {
        Object count = invoke(clipData, "getItemCount", null, null);
        if (count instanceof Integer && (Integer) count > 0) {
            return invoke(clipData, "getItemAt", new Class<?>[]{int.class}, new Object[]{0});
        }
        Object items = invoke(clipData, "getItems", null, null);
        if (items instanceof List) {
            List<?> list = (List<?>) items;
            if (!list.isEmpty()) return list.get(0);
        }
        return null;
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object[] args) {
        try {
            Method method = target.getClass().getMethod(
                    name, types != null ? types : new Class<?>[0]);
            try {
                method.setAccessible(true);
            } catch (Throwable ignored) {
            }
            return method.invoke(target, args);
        } catch (Throwable ignored) {
            return null;
        }
    }
}

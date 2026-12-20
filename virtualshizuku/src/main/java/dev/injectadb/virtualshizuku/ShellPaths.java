package dev.injectadb.virtualshizuku;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Lexical path helpers shared by the interpreter and transfer commands.
 * All virtual paths are POSIX-style and absolute; no host filesystem access
 * happens here.
 */
final class ShellPaths {
    static final String DEFAULT_CWD = "/data/local/tmp";

    private ShellPaths() {}

    /**
     * Resolve {@code path} against {@code cwd} and normalise {@code .} / {@code ..}
     * lexically. A null/empty path resolves to the normalised cwd (or the
     * default cwd when that is empty too).
     */
    static String resolve(String cwd, String path) {
        String base = cwd == null || cwd.isEmpty() ? DEFAULT_CWD : normalize(cwd);
        if (path == null || path.isEmpty()) return base;
        if (path.startsWith("/")) return normalize(path);
        return normalize(base + "/" + path);
    }

    /** Lexically normalise an absolute or relative POSIX path. */
    static String normalize(String path) {
        if (path == null || path.isEmpty()) return "/";
        Deque<String> parts = new ArrayDeque<>();
        int i = 0;
        while (i < path.length()) {
            while (i < path.length() && path.charAt(i) == '/') i++;
            int start = i;
            while (i < path.length() && path.charAt(i) != '/') i++;
            if (i == start) break;
            String part = path.substring(start, i);
            if (".".equals(part)) continue;
            if ("..".equals(part)) {
                if (!parts.isEmpty()) parts.removeLast();
                continue;
            }
            parts.addLast(part);
        }
        if (parts.isEmpty()) return "/";
        StringBuilder out = new StringBuilder();
        for (String part : parts) out.append('/').append(part);
        return out.toString();
    }
}

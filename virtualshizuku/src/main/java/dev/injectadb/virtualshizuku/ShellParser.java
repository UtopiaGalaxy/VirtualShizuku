package dev.injectadb.virtualshizuku;

import java.util.ArrayList;
import java.util.List;

/** Minimal POSIX-like tokenizer for Virtual Shell command lines. */
public final class ShellParser {
    private ShellParser() {}

    public static List<String> tokenize(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false, inDouble = false, escaped = false, hasToken = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (escaped) { cur.append(c); escaped = false; hasToken = true; continue; }
            if (c == '\\' && !inSingle) { escaped = true; continue; }
            if (c == '\'' && !inDouble) { inSingle = !inSingle; hasToken = true; continue; }
            if (c == '"' && !inSingle) { inDouble = !inDouble; hasToken = true; continue; }
            if (!inSingle && !inDouble && Character.isWhitespace(c)) {
                if (hasToken || cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); hasToken = false; }
                continue;
            }
            cur.append(c); hasToken = true;
        }
        if (hasToken || cur.length() > 0) out.add(cur.toString());
        return out;
    }

    /** Split a command line on unquoted ';' and '&&' into segments. */
    public static List<String> splitSegments(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false, inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            if (c == '"' && !inSingle) inDouble = !inDouble;
            if (!inSingle && !inDouble && c == ';') { addSegment(out, cur); continue; }
            if (!inSingle && !inDouble && c == '&' && i + 1 < line.length() && line.charAt(i + 1) == '&') {
                addSegment(out, cur); i++; continue;
            }
            cur.append(c);
        }
        addSegment(out, cur);
        return out;
    }

    private static void addSegment(List<String> out, StringBuilder cur) {
        String s = cur.toString().trim();
        if (!s.isEmpty()) out.add(s);
        cur.setLength(0);
    }
}

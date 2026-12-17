package dev.injectadb.virtualshizuku.service;

import java.util.List;

/**
 * Unified dumpsys text writer: Android-style two-space indent levels,
 * {@code section:} headers, {@code key=value} / {@code key: value} lines.
 *
 * <p>Replaces per-service hand-built string concatenation so every virtual
 * service dumps in the same shape. Output is byte-stable: lines end with a
 * single {@code \n}, no trailing blank lines.</p>
 */
public final class DumpWriter {
    private final StringBuilder out = new StringBuilder();
    private int indent;

    public DumpWriter indent() {
        indent++;
        return this;
    }

    public DumpWriter outdent() {
        if (indent > 0) indent--;
        return this;
    }

    /** Raw line at the current indent. */
    public DumpWriter line(String text) {
        pad();
        out.append(text).append('\n');
        return this;
    }

    /** {@code name:} header; following lines sit one level deeper. */
    public DumpWriter section(String name) {
        line(name + ":");
        indent++;
        return this;
    }

    public DumpWriter endSection() {
        return outdent();
    }

    /** {@code key=value} line (activity/package dump style). */
    public DumpWriter kv(String key, Object value) {
        pad();
        out.append(key).append('=').append(value).append('\n');
        return this;
    }

    /** {@code key: value} line (battery/power dump style). */
    public DumpWriter field(String key, Object value) {
        pad();
        out.append(key).append(": ").append(value).append('\n');
        return this;
    }

    /** One item per line at the current indent, no bullet prefix. */
    public DumpWriter list(List<String> items) {
        if (items != null) {
            for (String item : items) line(item);
        }
        return this;
    }

    private void pad() {
        for (int i = 0; i < indent; i++) out.append("  ");
    }

    @Override
    public String toString() {
        return out.toString();
    }
}

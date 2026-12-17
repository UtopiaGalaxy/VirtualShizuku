package dev.injectadb.virtualshizuku;

/**
 * Small structured output helper for dumpsys/virtual service reports.
 * Centralizes line endings, indentation, headings and key/value formatting so
 * individual handlers do not each assemble ad-hoc StringBuilder fragments.
 */
public final class DumpWriter {
    private final StringBuilder out = new StringBuilder();

    public DumpWriter heading(String title) {
        return line(title);
    }

    public DumpWriter line(String text) {
        out.append(text == null ? "" : text).append('\n');
        return this;
    }

    public DumpWriter line() {
        out.append('\n');
        return this;
    }

    /** Formats {@code key=value} (e.g. dumpsys activity top fields). */
    public DumpWriter field(String key, Object value) {
        return line(key + "=" + value);
    }

    /** Formats {@code indent + key: value}. */
    public DumpWriter property(String indent, String key, Object value) {
        return line((indent == null ? "" : indent) + key + ": " + value);
    }

    /** Appends preformatted multi-line text, ensuring one trailing newline. */
    public DumpWriter raw(String text) {
        if (text == null || text.isEmpty()) return this;
        out.append(text);
        if (text.charAt(text.length() - 1) != '\n') out.append('\n');
        return this;
    }

    public boolean isEmpty() {
        return out.length() == 0;
    }

    public String text() {
        return out.toString();
    }

    @Override public String toString() {
        return text();
    }
}

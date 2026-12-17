package dev.injectadb.virtualshizuku;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Minimal command schema: subcommand tree plus declared options.
 *
 * <p>Centralizes the global options every Android shell command accepts
 * ({@code --user}, {@code --display}) and drives a strict
 * {@link OptionParser} per subcommand so unknown options are reported
 * instead of silently kept as flags. Handlers still receive the same
 * {@link ParsedArgs} they always did; the schema only validates.</p>
 *
 * <p>Only subcommands registered here are strict. Unregistered subcommands
 * keep the legacy permissive parser, so real Android options we have not
 * declared yet do not break existing apps.</p>
 */
public final class CommandSchema {
    private static final class Sub {
        final String[] valueOptions;
        final String[] flagOptions;

        Sub(String[] valueOptions, String[] flagOptions) {
            this.valueOptions = valueOptions;
            this.flagOptions = flagOptions;
        }
    }

    private final String command;
    private final Map<String, Sub> subs = new LinkedHashMap<>();

    public CommandSchema(String command) {
        this.command = command;
    }

    public CommandSchema sub(String name, String[] valueOptions, String[] flagOptions) {
        subs.put(name, new Sub(
                valueOptions != null ? valueOptions : new String[0],
                flagOptions != null ? flagOptions : new String[0]));
        return this;
    }

    public boolean hasSub(String name) {
        return subs.containsKey(name);
    }

    /** Strict parser for a registered subcommand, null if unregistered. */
    public OptionParser parserFor(String sub) {
        Sub schema = subs.get(sub);
        if (schema == null) return null;
        return new OptionParser()
                .strict()
                .value("--user", "--display")
                .value(schema.valueOptions)
                .flag(schema.flagOptions);
    }

    /**
     * Android-style unknown-option error for a parsed result, or null when
     * every option was declared. Exit code 1 matches pm/am.
     */
    public String unknownOptionError(ParsedArgs parsed) {
        if (parsed == null || parsed.unknownOptions().isEmpty()) return null;
        return "Error: Unknown option: " + parsed.unknownOptions().get(0) + "\n"
                + "usage: " + command + " <subcommand> [options]\n";
    }
}

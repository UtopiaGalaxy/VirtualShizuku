package dev.injectadb.virtualshizuku;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generic GNU/Android-style option parser.
 *
 * <p>Supports {@code -x}, {@code -xyz}, {@code -xVALUE}, {@code -x VALUE},
 * {@code --flag}, {@code --opt=value}, {@code --opt value} and {@code --}.
 * Options may appear before or after positional arguments. Callers declare
 * which options consume a value; unknown options are preserved as flags so
 * newer Android commands do not break parser-wide.</p>
 */
public final class OptionParser {
    private final Set<String> valueOptions = new HashSet<>();
    private final Set<String> flagOptions = new HashSet<>();
    private boolean strict;

    public OptionParser value(String... names) {
        for (String name : names) if (name != null) valueOptions.add(name);
        return this;
    }

    public OptionParser flag(String... names) {
        for (String name : names) if (name != null) flagOptions.add(name);
        return this;
    }

    /** Report undeclared options in {@link ParsedArgs#unknownOptions()}. */
    public OptionParser strict() {
        strict = true;
        return this;
    }

    public ParsedArgs parse(String[] args) {
        List<String> positionals = new ArrayList<>();
        Map<String, List<String>> values = new LinkedHashMap<>();
        Set<String> flags = new HashSet<>();
        List<String> unknown = new ArrayList<>();
        if (args == null) return new ParsedArgs(positionals, values, flags, unknown);
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null) continue;
            if (arg.equals("--")) {
                for (int j = i + 1; j < args.length; j++) {
                    if (args[j] != null) positionals.add(args[j]);
                }
                break;
            }
            if (arg.equals("-") || arg.isEmpty() || arg.charAt(0) != '-') {
                positionals.add(arg);
                continue;
            }
            if (arg.startsWith("--")) {
                int eq = arg.indexOf('=');
                if (eq > 2) {
                    String name = arg.substring(0, eq);
                    if (strict && !valueOptions.contains(name)
                            && !flagOptions.contains(name)) unknown.add(name);
                    addValue(values, name, arg.substring(eq + 1));
                    continue;
                }
                if (valueOptions.contains(arg)) {
                    String value = i + 1 < args.length && args[i + 1] != null
                            ? args[++i] : "";
                    addValue(values, arg, value);
                } else {
                    if (strict && !flagOptions.contains(arg)) unknown.add(arg);
                    flags.add(arg);
                }
                continue;
            }
            for (int k = 1; k < arg.length(); k++) {
                String option = "-" + arg.charAt(k);
                if (valueOptions.contains(option)) {
                    String rest = arg.substring(k + 1);
                    String value;
                    if (!rest.isEmpty()) {
                        value = rest;
                    } else if (i + 1 < args.length && args[i + 1] != null) {
                        value = args[++i];
                    } else {
                        value = "";
                    }
                    addValue(values, option, value);
                    break;
                }
                if (strict && !flagOptions.contains(option)) unknown.add(option);
                flags.add(option);
            }
        }
        return new ParsedArgs(positionals, values, flags, unknown);
    }

    private static void addValue(Map<String, List<String>> values, String option, String value) {
        List<String> list = values.get(option);
        if (list == null) {
            list = new ArrayList<>();
            values.put(option, list);
        }
        list.add(value);
    }
}

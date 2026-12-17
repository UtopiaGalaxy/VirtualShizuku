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

    public OptionParser value(String... names) {
        for (String name : names) if (name != null) valueOptions.add(name);
        return this;
    }

    public OptionParser flag(String... names) {
        for (String name : names) if (name != null) flagOptions.add(name);
        return this;
    }

    public ParsedArgs parse(String[] args) {
        List<String> positionals = new ArrayList<>();
        Map<String, List<String>> values = new LinkedHashMap<>();
        Set<String> flags = new HashSet<>();
        Set<String> seenOptions = new java.util.LinkedHashSet<>();
        if (args == null) return new ParsedArgs(positionals, values, flags, seenOptions);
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
                    seenOptions.add(arg.substring(0, eq));
                    addValue(values, arg.substring(0, eq), arg.substring(eq + 1));
                    continue;
                }
                seenOptions.add(arg);
                if (valueOptions.contains(arg)) {
                    String value = i + 1 < args.length && args[i + 1] != null
                            ? args[++i] : "";
                    addValue(values, arg, value);
                } else {
                    flags.add(arg);
                }
                continue;
            }
            // GNU-style single-dash long options such as find's -name.
            if (valueOptions.contains(arg)) {
                seenOptions.add(arg);
                String value = i + 1 < args.length && args[i + 1] != null
                        ? args[++i] : "";
                addValue(values, arg, value);
                continue;
            }
            for (int k = 1; k < arg.length(); k++) {
                String option = "-" + arg.charAt(k);
                seenOptions.add(option);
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
                flags.add(option);
            }
        }
        return new ParsedArgs(positionals, values, flags, seenOptions);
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

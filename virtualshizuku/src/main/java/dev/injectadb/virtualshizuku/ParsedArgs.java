package dev.injectadb.virtualshizuku;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Result of {@link OptionParser}: ordered positionals plus named flags/values. */
public final class ParsedArgs {
    private final List<String> positionals;
    private final Map<String, List<String>> values;
    private final java.util.Set<String> flags;
    private final java.util.Set<String> seenOptions;

    ParsedArgs(List<String> positionals, Map<String, List<String>> values,
               java.util.Set<String> flags, java.util.Set<String> seenOptions) {
        this.positionals = positionals;
        this.values = values;
        this.flags = flags;
        this.seenOptions = seenOptions;
    }

    public List<String> positionals() {
        return Collections.unmodifiableList(positionals);
    }

    public String positional(int index) {
        return index >= 0 && index < positionals.size() ? positionals.get(index) : null;
    }

    public int positionalCount() {
        return positionals.size();
    }

    public String[] positionalArray() {
        return positionals.toArray(new String[0]);
    }

    public boolean has(String option) {
        return flags.contains(option) || values.containsKey(option);
    }

    public boolean hasValue(String option) {
        return values.containsKey(option);
    }

    public String value(String option) {
        List<String> list = values.get(option);
        return list != null && !list.isEmpty() ? list.get(list.size() - 1) : null;
    }

    public String value(String option, String fallback) {
        String value = value(option);
        return value != null ? value : fallback;
    }

    public List<String> values(String option) {
        List<String> list = values.get(option);
        return list != null ? list : Collections.<String>emptyList();
    }

    public Map<String, List<String>> allValues() {
        return Collections.unmodifiableMap(values);
    }

    /** Every option token encountered by OptionParser (known or not). */
    public java.util.Set<String> seenOptions() {
        return Collections.unmodifiableSet(seenOptions);
    }

    /** Parses {@code --user <id>} with 0 as the default. Returns -1 if invalid. */
    public int userId() {
        String value = value("--user");
        if (value == null || value.isEmpty()) return 0;
        try {
            int id = Integer.parseInt(value);
            return id >= 0 ? id : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Return a copy with the first {@code count} positionals removed. */
    public ParsedArgs dropPositionals(int count) {
        List<String> rest = new ArrayList<>();
        if (count < positionals.size()) {
            rest.addAll(positionals.subList(count, positionals.size()));
        }
        return new ParsedArgs(rest, new LinkedHashMap<>(values), flags,
                new java.util.LinkedHashSet<>(seenOptions));
    }
}

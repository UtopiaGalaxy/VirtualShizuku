package dev.injectadb.virtualshizuku;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Name/alias registry for VirtualShizuku command families. */
public final class CommandRouter {
    private final Map<String, VirtualCommand> commands = new LinkedHashMap<>();
    private final Map<String, VirtualCommand> aliases = new LinkedHashMap<>();

    public void register(VirtualCommand command) {
        if (command == null || command.name() == null) return;
        commands.put(command.name(), command);
    }

    public void register(String name, VirtualCommand command) {
        if (name != null && command != null) commands.put(name, command);
    }

    public void alias(String alias, String target) {
        VirtualCommand command = commands.get(target);
        if (alias != null && command != null) aliases.put(alias, command);
    }

    public VirtualCommand find(String name) {
        VirtualCommand command = commands.get(name);
        return command != null ? command : aliases.get(name);
    }

    public List<String> names() {
        return Collections.unmodifiableList(new ArrayList<>(commands.keySet()));
    }

    /** Registered command names plus aliases (for shim installation / listings). */
    public List<String> allNames() {
        List<String> names = new ArrayList<>(commands.keySet());
        names.addAll(aliases.keySet());
        return Collections.unmodifiableList(names);
    }
}

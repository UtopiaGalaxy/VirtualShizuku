package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Declarative command -> subcommand tree -> option schema -> handler.
 *
 * <p>OptionParser still owns GNU-style tokenization, but the schema decides
 * which options are valid for the matched subcommand path and rejects unknown
 * options before a handler runs. A root option is valid for every descendant;
 * an option declared on a subcommand is valid for that node and its children.</p>
 */
public final class CommandSchema {
    public static Builder builder(String name) {
        return new Builder(null, name);
    }

    /** Executes a matched leaf/default node with its remaining positionals. */
    public interface Handler {
        ShellCommandHandler.ShellResult execute(CommandContext context, ParsedArgs args);
    }

    public static final class Builder {
        private final Builder parent;
        private final String name;
        private final List<String> aliases = new ArrayList<>();
        private final Set<String> values = new LinkedHashSet<>();
        private final Set<String> flags = new LinkedHashSet<>();
        private final Map<String, Builder> children = new LinkedHashMap<>();
        private Capability capability;
        private Handler handler;
        private boolean allowUnknownOptions;

        private Builder(Builder parent, String name) {
            this.parent = parent;
            this.name = name;
        }

        public Builder value(String... options) {
            for (String option : options) if (option != null && !option.isEmpty()) values.add(option);
            return this;
        }

        public Builder flag(String... options) {
            for (String option : options) if (option != null && !option.isEmpty()) flags.add(option);
            return this;
        }

        public Builder aliases(String... names) {
            for (String name : names) if (name != null && !name.isEmpty()) aliases.add(name);
            return this;
        }

        public Builder capability(Capability value) {
            capability = value;
            return this;
        }

        public Builder handle(Handler value) {
            handler = value;
            return this;
        }

        /**
         * Dynamic dispatchers (such as cmd) opt out of root option validation
         * and pass the original argv to the selected child command, which
         * validates its own options.
         */
        public Builder allowUnknownOptions(boolean allow) {
            allowUnknownOptions = allow;
            return this;
        }

        /**
         * Creates a child builder attached to this tree and returns the child.
         * Configure it and call {@link #build()} (or {@link #end()} then keep
         * adding siblings through the parent variable).
         */
        public Builder node(String childName, String... childAliases) {
            Builder child = new Builder(this, childName);
            child.aliases.addAll(java.util.Arrays.asList(childAliases));
            children.put(childName, child);
            return child;
        }

        public Builder end() {
            return parent != null ? parent : this;
        }

        public CommandSchema build() {
            Builder root = this;
            while (root.parent != null) root = root.parent;
            Node rootNode = root.toNode();
            Set<String> allValues = new LinkedHashSet<>();
            Set<String> allFlags = new LinkedHashSet<>();
            collectOptions(rootNode, allValues, allFlags);
            return new CommandSchema(rootNode, allValues, allFlags);
        }

        private Node toNode() {
            Node node = new Node(name, aliases, values, flags, capability, handler,
                    allowUnknownOptions);
            for (Builder child : children.values()) node.children.add(child.toNode());
            return node;
        }

        private static void collectOptions(Node node, Set<String> values, Set<String> flags) {
            values.addAll(node.values);
            flags.addAll(node.flags);
            for (Node child : node.children) collectOptions(child, values, flags);
        }
    }

    private static final class Node {
        final String name;
        final List<String> aliases;
        final Set<String> values;
        final Set<String> flags;
        final Capability capability;
        final Handler handler;
        final boolean allowUnknownOptions;
        final List<Node> children = new ArrayList<>();

        Node(String name, List<String> aliases, Set<String> values, Set<String> flags,
             Capability capability, Handler handler, boolean allowUnknownOptions) {
            this.name = name;
            this.aliases = new ArrayList<>(aliases);
            this.values = new LinkedHashSet<>(values);
            this.flags = new LinkedHashSet<>(flags);
            this.capability = capability;
            this.handler = handler;
            this.allowUnknownOptions = allowUnknownOptions;
        }

        boolean matches(String token) {
            if (name.equals(token)) return true;
            return aliases.contains(token);
        }

        Node child(String token) {
            for (Node child : children) if (child.matches(token)) return child;
            return null;
        }
    }

    private static final class Match {
        final List<Node> path;
        final ParsedArgs args;
        final Node node;

        Match(List<Node> path, ParsedArgs args, Node node) {
            this.path = path;
            this.args = args;
            this.node = node;
        }
    }

    private final Node root;
    private final Set<String> allValueOptions;
    private final Set<String> allFlagOptions;

    private CommandSchema(Node root, Set<String> values, Set<String> flags) {
        this.root = root;
        this.allValueOptions = values;
        this.allFlagOptions = flags;
    }

    public String name() {
        return root.name;
    }

    public ShellCommandHandler.ShellResult execute(CommandContext context) {
        OptionParser parser = new OptionParser()
                .value(allValueOptions.toArray(new String[0]))
                .flag(allFlagOptions.toArray(new String[0]));
        ParsedArgs parsed = parser.parse(context.args);
        List<String> positionals = parsed.positionals();
        List<Node> path = new ArrayList<>();
        path.add(root);
        Node node = root;
        int consumed = 0;
        while (!node.children.isEmpty() && consumed < positionals.size()) {
            Node child = node.child(positionals.get(consumed));
            if (child == null) break;
            node = child;
            path.add(node);
            consumed++;
        }
        Set<String> allowed = new LinkedHashSet<>();
        for (Node step : path) {
            allowed.addAll(step.values);
            allowed.addAll(step.flags);
        }
        if (!node.allowUnknownOptions) {
            for (String option : parsed.seenOptions()) {
                if (!allowed.contains(option)) {
                    return ShellCommandHandler.ShellResult.error(
                            "Error: Unknown option: " + option + "\n"
                                    + "usage: " + commandPath(path) + " [options]\n");
                }
            }
        }
        if (node.handler == null) {
            String unknown = consumed < positionals.size()
                    ? positionals.get(consumed) : null;
            String what = unknown != null
                    ? commandPath(path) + " " + unknown
                    : commandPath(path);
            return new ShellCommandHandler.ShellResult(127, "",
                    "Unsupported in VirtualShizuku yet: " + what + "\n");
        }
        return node.handler.execute(context, parsed.dropPositionals(consumed));
    }

    public Capability capability(CommandContext context) {
        Match match = match(context);
        Capability result = null;
        for (Node node : match.path) {
            if (node.capability != null) result = node.capability;
        }
        return result != null ? result : Capability.SHELL_COMMANDS;
    }

    private Match match(CommandContext context) {
        OptionParser parser = new OptionParser()
                .value(allValueOptions.toArray(new String[0]))
                .flag(allFlagOptions.toArray(new String[0]));
        ParsedArgs parsed = parser.parse(context.args);
        List<String> positionals = parsed.positionals();
        List<Node> path = new ArrayList<>();
        path.add(root);
        Node node = root;
        int consumed = 0;
        while (!node.children.isEmpty() && consumed < positionals.size()) {
            Node child = node.child(positionals.get(consumed));
            if (child == null) break;
            node = child;
            path.add(node);
            consumed++;
        }
        return new Match(path, parsed, node);
    }

    private static String commandPath(List<Node> path) {
        StringBuilder out = new StringBuilder();
        for (Node node : path) {
            if (out.length() > 0) out.append(' ');
            out.append(node.name);
        }
        return out.toString();
    }
}

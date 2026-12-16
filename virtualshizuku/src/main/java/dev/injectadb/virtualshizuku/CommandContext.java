package dev.injectadb.virtualshizuku;

import java.util.Arrays;

/** Per-invocation context shared by all VirtualShizuku command handlers. */
public final class CommandContext {
    public final String command;
    public final String pkg;
    public final String[] args;
    public final byte[] stdin;
    public final String cwd;

    public CommandContext(String command, String pkg, String[] args,
                          byte[] stdin, String cwd) {
        this.command = command;
        this.pkg = pkg;
        this.args = args != null ? args : new String[0];
        this.stdin = stdin;
        this.cwd = cwd;
    }

    public String arg(int index) {
        return index >= 0 && index < args.length ? args[index] : null;
    }

    public int argCount() {
        return args.length;
    }

    /** Context for {@code cmd <service> ...}: arguments after the service token. */
    public CommandContext shift(int count, String newCommand) {
        if (count <= 0) return new CommandContext(newCommand, pkg, args, stdin, cwd);
        String[] rest = count >= args.length ? new String[0]
                : Arrays.copyOfRange(args, count, args.length);
        return new CommandContext(newCommand, pkg, rest, stdin, cwd);
    }
}

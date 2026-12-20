package dev.injectadb.virtualshizuku;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Per-invocation context shared by all VirtualShizuku command handlers. */
public final class CommandContext {
    public final String command;
    public final String pkg;
    public final String[] args;
    public final byte[] stdin;
    public final String cwd;
    /**
     * Environment visible to the command (exported shell variables plus any
     * per-command assignment prefix). Never null. Handlers must treat this as
     * read-only; process mutations belong to the interpreter session.
     */
    public final Map<String, String> env;
    /**
     * Process stdin when the command's input is a live stream (script or
     * interactive shell). Commands read it lazily through {@link #readStdin()}
     * so a command that does not consume stdin never blocks on it.
     */
    private final InputStream stdinStream;

    public CommandContext(String command, String pkg, String[] args,
                          byte[] stdin, String cwd) {
        this(command, pkg, args, stdin, cwd, new LinkedHashMap<String, String>());
    }

    public CommandContext(String command, String pkg, String[] args,
                          byte[] stdin, String cwd, Map<String, String> env) {
        this(command, pkg, args, stdin, null, cwd, env);
    }

    public CommandContext(String command, String pkg, String[] args,
                          byte[] stdin, InputStream stdinStream, String cwd,
                          Map<String, String> env) {
        this.command = command;
        this.pkg = pkg;
        this.args = args != null ? args : new String[0];
        this.stdin = stdin;
        this.stdinStream = stdinStream;
        this.cwd = cwd;
        this.env = env != null ? env : new LinkedHashMap<String, String>();
    }

    public String arg(int index) {
        return index >= 0 && index < args.length ? args[index] : null;
    }

    public int argCount() {
        return args.length;
    }

    /** Environment value, or null when unset. */
    public String env(String name) {
        return name != null ? env.get(name) : null;
    }

    /**
     * Return stdin bytes, reading the live process stream lazily until EOF
     * when no fixed byte array was supplied. Returns null when the command has
     * no stdin at all (as with legacy execute() calls without input).
     */
    public byte[] readStdin() {
        if (stdin != null) return stdin;
        if (stdinStream == null) return null;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stdinStream.read(buf)) != -1) {
                if (n > 0) out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    /** Context for {@code cmd <service> ...}: arguments after the service token. */
    public CommandContext shift(int count, String newCommand) {
        if (count <= 0) {
            return new CommandContext(newCommand, pkg, args, stdin, stdinStream, cwd, env);
        }
        String[] rest = count >= args.length ? new String[0]
                : Arrays.copyOfRange(args, count, args.length);
        return new CommandContext(newCommand, pkg, rest, stdin, stdinStream, cwd, env);
    }

    /** Lazy stdin source used by file utilities that only sometimes read stdin. */
    public interface StdinSource {
        byte[] read();
    }
}

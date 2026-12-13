package dev.injectadb.api;

/**
 * One Virtual Shell command family (pm, am, cmd, settings, ...).
 * Commands are parsed and routed to container services or injected
 * clients; they are never executed by a real host shell.
 */
public interface ShellCommandHandler {

    /** Command name, e.g. "pm". */
    String command();

    Capability requiredCapability(String[] args);

    ShellResult execute(String requestingPackage, String[] args);

    final class ShellResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public ShellResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        public static ShellResult ok(String stdout) {
            return new ShellResult(0, stdout, "");
        }

        public static ShellResult error(String stderr) {
            return new ShellResult(1, "", stderr);
        }
    }
}

package dev.injectadb.api;

import java.nio.charset.StandardCharsets;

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
        /**
         * Raw stdout/stderr. Text commands keep these in sync with the
         * String fields; binary commands (cat/head on PNG data) rely on the
         * exact bytes so socket transports never mangle them through UTF-8.
         */
        public final byte[] stdoutBytes;
        public final byte[] stderrBytes;

        public ShellResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
            this.stdoutBytes = stdout.getBytes(StandardCharsets.UTF_8);
            this.stderrBytes = stderr.getBytes(StandardCharsets.UTF_8);
        }

        public ShellResult(int exitCode, byte[] stdout, byte[] stderr) {
            this.exitCode = exitCode;
            this.stdoutBytes = stdout != null ? stdout : new byte[0];
            this.stderrBytes = stderr != null ? stderr : new byte[0];
            this.stdout = new String(this.stdoutBytes, StandardCharsets.UTF_8);
            this.stderr = new String(this.stderrBytes, StandardCharsets.UTF_8);
        }

        public static ShellResult ok(String stdout) {
            return new ShellResult(0, stdout, "");
        }

        public static ShellResult error(String stderr) {
            return new ShellResult(1, "", stderr);
        }

        public static ShellResult ok(byte[] stdout) {
            return new ShellResult(0, stdout, new byte[0]);
        }

        public static ShellResult fromBytes(int exitCode, byte[] stdout, byte[] stderr) {
            return new ShellResult(exitCode, stdout, stderr);
        }
    }
}

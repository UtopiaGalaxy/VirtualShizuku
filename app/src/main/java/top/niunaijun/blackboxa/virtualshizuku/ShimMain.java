package top.niunaijun.blackboxa.virtualshizuku;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Entry point of PATH shims in the dedicated VirtualShizuku process.
 * Forwards argv to the VirtualShell over a unix socket and replays
 * stdout/exit code, so exec("dumpsys ...") inside a UserService gets
 * virtual, policy-checked output instead of real system data.
 */
public final class ShimMain {
    public static void main(String[] args) {
        int exit = 127;
        try (LocalSocket socket = new LocalSocket()) {
            socket.connect(new LocalSocketAddress(
                    VirtualShizukuProcessService.SOCKET_NAME,
                    LocalSocketAddress.Namespace.ABSTRACT));
            OutputStream out = socket.getOutputStream();
            String pkg = System.getenv("VSHIZUKU_PACKAGE");
            out.write(((pkg != null ? pkg : "unknown") + "\n").getBytes(StandardCharsets.UTF_8));
            StringBuilder command = new StringBuilder();
            for (String arg : args) {
                if (command.length() > 0) command.append(' ');
                command.append(arg.contains(" ") ? "'" + arg + "'" : arg);
            }
            out.write((command + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("__VSHIZUKU_EXIT__")) {
                    exit = Integer.parseInt(line.substring("__VSHIZUKU_EXIT__".length()));
                } else {
                    System.out.println(line);
                }
            }
        } catch (Throwable t) {
            System.err.println("virtualshizuku shim: " + t.getMessage());
        }
        System.exit(exit);
    }
}

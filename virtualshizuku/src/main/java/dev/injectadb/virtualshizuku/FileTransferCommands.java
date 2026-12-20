package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Shell commands for moving files between the container and the external
 * transfer root: {@code push}, {@code pull}, {@code sync} and
 * {@code external-root}. All four require {@link Capability#FILE_ACCESS} and
 * are registered in {@link VirtualShell#registerCommands()}.
 */
final class FileTransferCommands {
    private FileTransferCommands() {}

    static List<VirtualCommand> create(VirtualShell shell) {
        List<VirtualCommand> commands = new ArrayList<VirtualCommand>();
        commands.add(new PushCommand(shell));
        commands.add(new PullCommand(shell));
        commands.add(new SyncCommand(shell));
        commands.add(new ExternalRootCommand(shell));
        return commands;
    }

    private static abstract class Base implements VirtualCommand {
        final VirtualShell shell;
        final String name;

        Base(VirtualShell shell, String name) {
            this.shell = shell;
            this.name = name;
        }

        @Override public String name() {
            return name;
        }

        @Override public Capability capability(CommandContext context) {
            return Capability.FILE_ACCESS;
        }

        @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
            try {
                return run(context);
            } catch (IllegalArgumentException e) {
                return fail(e.getMessage());
            } catch (IllegalStateException e) {
                return fail(e.getMessage());
            } catch (IOException e) {
                return fail(e.getMessage());
            }
        }

        abstract ShellCommandHandler.ShellResult run(CommandContext context) throws IOException;

        ShellCommandHandler.ShellResult fail(String message) {
            String text = message != null && !message.isEmpty() ? message : "operation failed";
            return ShellCommandHandler.ShellResult.error(name + ": " + text + "\n");
        }
    }

    // ------------------------------------------------------------------
    // Argument / path helpers
    // ------------------------------------------------------------------

    private static String containerAbs(CommandContext context, String path) {
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("container path is empty");
        }
        return ShellPaths.resolve(context.cwd, path);
    }

    private static File resolveContainer(VirtualShell shell, String pkg, String abs,
                                         String displayPath) {
        File file = shell.services().files.resolve(pkg, abs, null);
        if (file == null) {
            throw new IllegalArgumentException("container path is not accessible: "
                    + displayPath);
        }
        return file;
    }

    private static String resolveExternal(VirtualShell shell, String pkg, String path) {
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("external path is empty");
        }
        String real = shell.container().resolveExternalPath(pkg, path);
        if (real == null || real.isEmpty()) {
            throw new IllegalArgumentException("external path is not available: " + path);
        }
        return real;
    }

    private static File ensureContainerDir(VirtualShell shell, String pkg, String abs,
                                           String displayPath) throws IOException {
        File dir = resolveContainer(shell, pkg, abs, displayPath);
        if (dir.exists()) {
            if (!dir.isDirectory()) {
                throw new IllegalArgumentException("not a directory: " + displayPath);
            }
            return dir;
        }
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("cannot create container directory: " + displayPath);
        }
        return dir;
    }

    private static void ensureContainerParent(VirtualShell shell, String pkg, String abs,
                                              String displayPath) throws IOException {
        int slash = abs.lastIndexOf('/');
        String parent = slash <= 0 ? "/" : abs.substring(0, slash);
        if (parent.equals(abs)) return;
        ensureContainerDir(shell, pkg, parent, displayPath);
    }

    private static void ensureHostDir(File dir, String displayPath) throws IOException {
        if (dir.exists()) {
            if (!dir.isDirectory()) {
                throw new IllegalArgumentException("not a directory: " + displayPath);
            }
            return;
        }
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("cannot create directory: " + displayPath);
        }
    }

    private static void ensureHostParent(File file, String displayPath) throws IOException {
        File parent = file.getParentFile();
        if (parent == null) return;
        if (parent.exists()) {
            if (!parent.isDirectory()) {
                throw new IllegalArgumentException("parent is not a directory: " + displayPath);
            }
            return;
        }
        if (!parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("cannot create parent directory for: " + displayPath);
        }
    }

    private static final class Stats {
        long files;
        long bytes;
    }

    private static long pushFile(VirtualFileTransfer transfer, String pkg, File source,
                                 String containerAbs) throws IOException {
        VirtualFileTransfer.PushSession session = transfer.openPush(pkg, containerAbs, false);
        boolean success = false;
        try {
            FileInputStream in = new FileInputStream(source);
            try {
                byte[] buffer = new byte[VirtualFileTransfer.MAX_CHUNK_SIZE];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (n == 0) continue;
                    byte[] chunk = n == buffer.length ? buffer : Arrays.copyOf(buffer, n);
                    session.write(chunk);
                }
            } finally {
                closeQuietly(in);
            }
            long written = session.finish();
            success = true;
            return written;
        } finally {
            if (!success) session.abort();
        }
    }

    private static long pullFile(VirtualFileTransfer transfer, String pkg, String containerAbs,
                                 File destination) throws IOException {
        VirtualFileTransfer.PullSession session = transfer.openPull(pkg, containerAbs);
        try {
            FileOutputStream out = new FileOutputStream(destination, false);
            try {
                long total = 0;
                while (true) {
                    byte[] chunk = session.read(VirtualFileTransfer.MAX_CHUNK_SIZE);
                    if (chunk.length == 0) break;
                    out.write(chunk);
                    total += chunk.length;
                }
                out.flush();
                return total;
            } finally {
                closeQuietly(out);
            }
        } finally {
            session.close();
        }
    }

    private static void pushTree(VirtualFileTransfer transfer, VirtualShell shell, String pkg,
                                 File sourceDir, String destDirAbs, Stats stats,
                                 String displayPath) throws IOException {
        File[] children = sourceDir.listFiles();
        if (children == null) {
            throw new IOException("cannot read directory: " + displayPath);
        }
        for (File child : children) {
            String childAbs = ShellPaths.resolve(destDirAbs, child.getName());
            if (child.isDirectory()) {
                ensureContainerDir(shell, pkg, childAbs, child.getName());
                pushTree(transfer, shell, pkg, child, childAbs, stats, displayPath);
            } else if (child.isFile()) {
                long bytes = pushFile(transfer, pkg, child, childAbs);
                stats.files++;
                stats.bytes += bytes;
            }
        }
    }

    private static void pullTree(VirtualFileTransfer transfer, VirtualShell shell, String pkg,
                                 String sourceDirAbs, File destDir, Stats stats,
                                 String displayPath) throws IOException {
        File sourceDir = resolveContainer(shell, pkg, sourceDirAbs, displayPath);
        if (!sourceDir.exists()) {
            throw new IllegalArgumentException("No such file or directory: " + displayPath);
        }
        if (!sourceDir.isDirectory()) {
            throw new IllegalArgumentException("Not a directory: " + displayPath);
        }
        File[] children = sourceDir.listFiles();
        if (children == null) {
            throw new IOException("cannot read container directory: " + displayPath);
        }
        for (File child : children) {
            String childAbs = ShellPaths.resolve(sourceDirAbs, child.getName());
            File destChild = new File(destDir, child.getName());
            if (child.isDirectory()) {
                ensureHostDir(destChild, child.getName());
                pullTree(transfer, shell, pkg, childAbs, destChild, stats, displayPath);
            } else if (child.isFile()) {
                ensureHostParent(destChild, child.getName());
                long bytes = pullFile(transfer, pkg, childAbs, destChild);
                stats.files++;
                stats.bytes += bytes;
            }
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // push [-r] <externalPath> <containerPath>
    // ------------------------------------------------------------------

    private static final class PushCommand extends Base {
        PushCommand(VirtualShell shell) {
            super(shell, "push");
        }

        @Override ShellCommandHandler.ShellResult run(CommandContext context) throws IOException {
            boolean recursive = false;
            List<String> positional = new ArrayList<String>();
            for (String arg : context.args) {
                if ("-r".equals(arg) || "-R".equals(arg)) {
                    recursive = true;
                } else if (arg != null && arg.startsWith("-") && arg.length() > 1) {
                    return fail("unknown option: " + arg + "\nusage: push [-r] <externalPath> <containerPath>");
                } else if (arg != null) {
                    positional.add(arg);
                }
            }
            if (positional.size() != 2) {
                return fail("usage: push [-r] <externalPath> <containerPath>");
            }
            String externalPath = positional.get(0);
            String containerPath = positional.get(1);
            File source = new File(resolveExternal(shell, context.pkg, externalPath));
            if (!source.exists()) {
                return fail("No such file or directory: " + externalPath);
            }
            if (!source.isFile() && !source.isDirectory()) {
                return fail("not a regular file or directory: " + externalPath);
            }
            String destAbs = containerAbs(context, containerPath);
            File dest = resolveContainer(shell, context.pkg, destAbs, containerPath);
            VirtualFileTransfer transfer = shell.fileTransfer();
            Stats stats = new Stats();
            if (source.isDirectory()) {
                if (!recursive) {
                    return fail(externalPath + " is a directory (use -r)");
                }
                if (dest.exists() && !dest.isDirectory()) {
                    return fail("destination is not a directory: " + containerPath);
                }
                String finalAbs = dest.exists()
                        ? ShellPaths.resolve(destAbs, source.getName()) : destAbs;
                ensureContainerDir(shell, context.pkg, finalAbs, containerPath);
                pushTree(transfer, shell, context.pkg, source, finalAbs, stats, externalPath);
            } else {
                String finalAbs = dest.exists() && dest.isDirectory()
                        ? ShellPaths.resolve(destAbs, source.getName()) : destAbs;
                long bytes = pushFile(transfer, context.pkg, source, finalAbs);
                stats.files++;
                stats.bytes += bytes;
            }
            return ShellCommandHandler.ShellResult.ok("push: " + stats.files
                    + " file(s), " + stats.bytes + " byte(s)\n");
        }
    }

    // ------------------------------------------------------------------
    // pull [-r] <containerPath> <externalPath>
    // ------------------------------------------------------------------

    private static final class PullCommand extends Base {
        PullCommand(VirtualShell shell) {
            super(shell, "pull");
        }

        @Override ShellCommandHandler.ShellResult run(CommandContext context) throws IOException {
            boolean recursive = false;
            List<String> positional = new ArrayList<String>();
            for (String arg : context.args) {
                if ("-r".equals(arg) || "-R".equals(arg)) {
                    recursive = true;
                } else if (arg != null && arg.startsWith("-") && arg.length() > 1) {
                    return fail("unknown option: " + arg + "\nusage: pull [-r] <containerPath> <externalPath>");
                } else if (arg != null) {
                    positional.add(arg);
                }
            }
            if (positional.size() != 2) {
                return fail("usage: pull [-r] <containerPath> <externalPath>");
            }
            String containerPath = positional.get(0);
            String externalPath = positional.get(1);
            String sourceAbs = containerAbs(context, containerPath);
            File source = resolveContainer(shell, context.pkg, sourceAbs, containerPath);
            if (!source.exists()) {
                return fail("No such file or directory: " + containerPath);
            }
            File dest = new File(resolveExternal(shell, context.pkg, externalPath));
            VirtualFileTransfer transfer = shell.fileTransfer();
            Stats stats = new Stats();
            if (source.isDirectory()) {
                if (!recursive) {
                    return fail(containerPath + " is a directory (use -r)");
                }
                File finalDest = dest.exists() && dest.isDirectory()
                        ? new File(dest, source.getName()) : dest;
                ensureHostDir(finalDest, externalPath);
                pullTree(transfer, shell, context.pkg, sourceAbs, finalDest, stats,
                        containerPath);
            } else if (source.isFile()) {
                File finalDest = dest.exists() && dest.isDirectory()
                        ? new File(dest, source.getName()) : dest;
                ensureHostParent(finalDest, externalPath);
                long bytes = pullFile(transfer, context.pkg, sourceAbs, finalDest);
                stats.files++;
                stats.bytes += bytes;
            } else {
                return fail("not a regular file or directory: " + containerPath);
            }
            return ShellCommandHandler.ShellResult.ok("pull: " + stats.files
                    + " file(s), " + stats.bytes + " byte(s)\n");
        }
    }

    // ------------------------------------------------------------------
    // sync [--pull] <pathA> <pathB>
    // ------------------------------------------------------------------

    private static final class SyncCommand extends Base {
        SyncCommand(VirtualShell shell) {
            super(shell, "sync");
        }

        @Override ShellCommandHandler.ShellResult run(CommandContext context) throws IOException {
            if (context.args.length == 0) {
                // Toybox sync compatibility: no-op success.
                return ShellCommandHandler.ShellResult.ok("");
            }
            boolean pull = false;
            List<String> positional = new ArrayList<String>();
            for (String arg : context.args) {
                if ("--pull".equals(arg)) {
                    pull = true;
                } else if (arg != null && arg.startsWith("-") && arg.length() > 1) {
                    return fail("unknown option: " + arg
                            + "\nusage: sync [--pull] <pathA> <pathB>");
                } else if (arg != null) {
                    positional.add(arg);
                }
            }
            if (positional.size() != 2) {
                return fail("usage: sync [--pull] <pathA> <pathB>");
            }
            String pathA = positional.get(0);
            String pathB = positional.get(1);
            VirtualFileTransfer transfer = shell.fileTransfer();
            Stats stats = new Stats();
            if (pull) {
                // container pathA -> external pathB
                String sourceAbs = containerAbs(context, pathA);
                File source = resolveContainer(shell, context.pkg, sourceAbs, pathA);
                if (!source.exists()) {
                    return fail("No such file or directory: " + pathA);
                }
                File dest = new File(resolveExternal(shell, context.pkg, pathB));
                if (source.isDirectory()) {
                    if (dest.exists() && !dest.isDirectory()) {
                        return fail("destination is not a directory: " + pathB);
                    }
                    ensureHostDir(dest, pathB);
                    pullTree(transfer, shell, context.pkg, sourceAbs, dest, stats, pathA);
                } else if (source.isFile()) {
                    if (dest.exists() && dest.isDirectory()) {
                        return fail("destination is a directory: " + pathB);
                    }
                    ensureHostParent(dest, pathB);
                    long bytes = pullFile(transfer, context.pkg, sourceAbs, dest);
                    stats.files++;
                    stats.bytes += bytes;
                } else {
                    return fail("not a regular file or directory: " + pathA);
                }
            } else {
                // external pathA -> container pathB
                File source = new File(resolveExternal(shell, context.pkg, pathA));
                if (!source.exists()) {
                    return fail("No such file or directory: " + pathA);
                }
                String destAbs = containerAbs(context, pathB);
                File dest = resolveContainer(shell, context.pkg, destAbs, pathB);
                if (source.isDirectory()) {
                    if (dest.exists() && !dest.isDirectory()) {
                        return fail("destination is not a directory: " + pathB);
                    }
                    ensureContainerDir(shell, context.pkg, destAbs, pathB);
                    pushTree(transfer, shell, context.pkg, source, destAbs, stats, pathA);
                } else if (source.isFile()) {
                    if (dest.exists() && dest.isDirectory()) {
                        return fail("destination is a directory: " + pathB);
                    }
                    ensureContainerParent(shell, context.pkg, destAbs, pathB);
                    long bytes = pushFile(transfer, context.pkg, source, destAbs);
                    stats.files++;
                    stats.bytes += bytes;
                } else {
                    return fail("not a regular file or directory: " + pathA);
                }
            }
            return ShellCommandHandler.ShellResult.ok("sync: complete (" + stats.files
                    + " file(s), " + stats.bytes + " byte(s))\n");
        }
    }

    // ------------------------------------------------------------------
    // external-root
    // ------------------------------------------------------------------

    private static final class ExternalRootCommand extends Base {
        ExternalRootCommand(VirtualShell shell) {
            super(shell, "external-root");
        }

        @Override ShellCommandHandler.ShellResult run(CommandContext context) {
            String root = shell.container().resolveExternalPath(context.pkg, ".");
            if (root == null || root.isEmpty()) {
                return ShellCommandHandler.ShellResult.error(
                        "external transfer root not available\n");
            }
            String display = shell.container().displayExternalPath(context.pkg, root);
            String output = display != null && !display.isEmpty() ? display : root;
            return ShellCommandHandler.ShellResult.ok(output + "\n");
        }
    }
}

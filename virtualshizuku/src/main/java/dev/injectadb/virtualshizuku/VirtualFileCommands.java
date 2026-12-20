package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualActivityService;
import dev.injectadb.virtualshizuku.service.VirtualFileService;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * File and shell utility commands implemented against the virtual filesystem.
 * Paths are always resolved through VirtualContainer.resolveShellPath(); we
 * never run a host binary and never print the container-private path.
 */
final class VirtualFileCommands {
    private static final int MAX_READ = 4 * 1024 * 1024;
    private static final int MAX_WALK = 20000;

    private final VirtualFileService files;
    private final VirtualActivityService activities;
    private final ThreadLocal<String> currentCwd = new ThreadLocal<>();
    private final ThreadLocal<CommandContext.StdinSource> currentStdin = new ThreadLocal<>();

    VirtualFileCommands(VirtualFileService files, VirtualActivityService activities) {
        this.files = files;
        this.activities = activities;
    }

    /** Command-schema registrations for all legacy file utility handlers. */
    List<VirtualCommand> commands() {
        List<VirtualCommand> result = new ArrayList<>();
        add(result, "ls", null, new String[]{"-l", "-a"});
        add(result, "cat", null, null);
        add(result, "stat", null, null);
        add(result, "mkdir", null, new String[]{"-p"});
        add(result, "rm", null, new String[]{"-r", "-R", "-f"});
        add(result, "rmdir", null, null);
        add(result, "mv", null, null);
        add(result, "cp", null, new String[]{"-r", "-R"});
        add(result, "chmod", null, new String[]{"-R"});
        add(result, "readlink", null, null);
        add(result, "realpath", null, null);
        add(result, "find", new String[]{"-name"}, null);
        add(result, "grep",
                new String[]{"-m", "--max-count", "-e", "-A", "-B", "-C"},
                new String[]{"-n", "-i", "-v", "-q", "-c", "-o", "-E", "-F"});
        String[] digits = new String[10];
        for (int i = 0; i < digits.length; i++) digits[i] = "-" + i;
        add(result, "head", new String[]{"-n", "-c"}, digits);
        add(result, "tail", new String[]{"-n", "-c"}, digits);
        add(result, "wc", null, new String[]{"-l", "-w", "-c"});
        add(result, "df", null, null);
        add(result, "du", null, null);
        add(result, "ps", null, new String[]{"-A", "-e", "-f", "-T", "-x", "-a"});
        add(result, "pidof", null, null);
        add(result, "kill", null, alnumFlags());
        add(result, "uname", null, new String[]{"-a", "-r", "-s", "-m", "-n"});
        add(result, "date", null, new String[]{"-u", "--utc"});
        add(result, "sleep", null, null);
        String[] testFlags = {"-n", "-z", "-e", "-a", "-f", "-d", "-s", "-r", "-w",
                "-x", "-q", "-g", "-t", "-l"};
        add(result, "test", null, testFlags);
        add(result, "[", null, testFlags);
        add(result, "true", null, null);
        add(result, "false", null, null);
        add(result, "printf", null, null);
        return result;
    }

    private void add(List<VirtualCommand> out, final String name,
                     String[] values, String[] flags) {
        CommandSchema.Builder builder = CommandSchema.builder(name)
                .capability(Capability.FILE_ACCESS);
        if (values != null) builder.value(values);
        if (flags != null) builder.flag(flags);
        builder.handle((ctx, args) -> run(ctx.pkg, name, ctx.args, ctx::readStdin, ctx.cwd));
        out.add(new SchemaCommand(builder.build()));
    }

    private static String[] alnumFlags() {
        String chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        String[] flags = new String[chars.length()];
        for (int i = 0; i < flags.length; i++) flags[i] = "-" + chars.charAt(i);
        return flags;
    }

    ShellCommandHandler.ShellResult run(String pkg, String cmd, String[] args) {
        return run(pkg, cmd, args, fixedStdin(null), null);
    }

    ShellCommandHandler.ShellResult run(String pkg, String cmd, String[] args,
                                        byte[] stdin, String cwd) {
        return run(pkg, cmd, args, fixedStdin(stdin), cwd);
    }

    ShellCommandHandler.ShellResult run(String pkg, String cmd, String[] args,
                                        CommandContext.StdinSource stdin, String cwd) {
        currentCwd.set(cwd);
        currentStdin.set(stdin);
        try {
            return dispatch(pkg, cmd, args);
        } finally {
            currentCwd.remove();
            currentStdin.remove();
        }
    }

    private static CommandContext.StdinSource fixedStdin(final byte[] stdin) {
        return new CommandContext.StdinSource() {
            @Override public byte[] read() {
                return stdin;
            }
        };
    }

    /** Read the current command's stdin only when a handler actually needs it. */
    private byte[] stdinBytes() {
        CommandContext.StdinSource source = currentStdin.get();
        return source != null ? source.read() : null;
    }

    private ShellCommandHandler.ShellResult dispatch(String pkg, String cmd, String[] args) {
        switch (cmd) {
            case "ls": return ls(pkg, args);
            case "cat": return cat(pkg, args);
            case "stat": return stat(pkg, args);
            case "mkdir": return mkdir(pkg, args);
            case "rm": return rm(pkg, args);
            case "rmdir": return rmdir(pkg, args);
            case "mv": return mv(pkg, args);
            case "cp": return cp(pkg, args);
            case "chmod": return chmod(pkg, args);
            case "readlink": return readlink(pkg, args);
            case "realpath": return realpath(pkg, args);
            case "find": return find(pkg, args);
            case "grep": return grep(pkg, args);
            case "head": return headTail(pkg, args, true);
            case "tail": return headTail(pkg, args, false);
            case "wc": return wc(pkg, args);
            case "df": return df(pkg, args);
            case "du": return du(pkg, args);
            case "ps": return ps();
            case "pidof": return pidof(pkg, args);
            case "kill": return kill(pkg, args);
            case "uname": return uname(args);
            case "date": return date(args);
            case "sleep": return sleep(args);
            case "test": return test(pkg, args, false);
            case "[": return test(pkg, args, true);
            case "true": return ShellCommandHandler.ShellResult.ok("");
            case "false": return new ShellCommandHandler.ShellResult(1, "", "");
            case "printf": return printf(args);
            default: return null;
        }
    }

    private File resolve(String pkg, String path) {
        return files.resolve(pkg, path, currentCwd.get());
    }

    private String display(String pkg, File f) {
        return files.display(pkg, f);
    }

    private ShellCommandHandler.ShellResult ls(String pkg, String[] args) {
        boolean longFormat = false, all = false;
        List<String> paths = new ArrayList<>();
        for (String a : args) {
            if (a.startsWith("-") && a.length() > 1) {
                if (a.contains("l")) longFormat = true;
                if (a.contains("a")) all = true;
            } else paths.add(a);
        }
        if (paths.isEmpty()) paths.add(".");
        StringBuilder out = new StringBuilder();
        for (String p : paths) {
            File f = resolve(pkg, p);
            if (f == null) return err("ls: " + p + ": path is not accessible\n");
            if (!f.exists()) return err("ls: " + p + ": No such file or directory\n");
            if (!f.isDirectory()) {
                out.append(longFormat ? longLine(pkg, f, p) : p).append("\n");
                continue;
            }
            if (paths.size() > 1) out.append(p).append(":\n");
            File[] children = f.listFiles();
            if (children == null) children = new File[0];
            Arrays.sort(children, new Comparator<File>() {
                @Override public int compare(File a, File b) {
                    return a.getName().compareTo(b.getName());
                }
            });
            for (File child : children) {
                if (!all && child.getName().startsWith(".")) continue;
                if (longFormat) out.append(longLine(pkg, child, child.getName()));
                else out.append(child.getName()).append("\n");
            }
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    private static String longLine(String pkg, File f, String name) {
        char type = f.isDirectory() ? 'd' : (f.isFile() ? '-' : 'l');
        String perms = (f.canRead() ? "r" : "-") + (f.canWrite() ? "w" : "-")
                + (f.canExecute() ? "x" : "-");
        return type + perms + perms + perms + " " + f.length() + " " + name + "\n";
    }

    private ShellCommandHandler.ShellResult cat(String pkg, String[] args) {
        if (args.length == 0) {
            byte[] stdin = stdinBytes();
            return ShellCommandHandler.ShellResult.ok(stdin != null ? stdin : new byte[0]);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String p : args) {
            if (p.equals("-")) {
                byte[] stdin = stdinBytes();
                if (stdin != null) out.write(stdin, 0, stdin.length);
                continue;
            }
            File f = resolve(pkg, p);
            if (f == null) return err("cat: " + p + ": path is not accessible\n");
            if (!f.isFile()) return err("cat: " + p + ": No such file\n");
            try {
                byte[] data = readLimited(f, MAX_READ);
                out.write(data, 0, data.length);
            } catch (IOException e) {
                return err("cat: " + p + ": " + e.getMessage() + "\n");
            }
        }
        return ShellCommandHandler.ShellResult.ok(out.toByteArray());
    }

    private ShellCommandHandler.ShellResult stat(String pkg, String[] args) {
        if (args.length == 0) return err("stat: missing file\n");
        StringBuilder out = new StringBuilder();
        for (String p : args) {
            File f = resolve(pkg, p);
            if (f == null) return err("stat: " + p + ": path is not accessible\n");
            if (!f.exists()) return err("stat: " + p + ": No such file\n");
            out.append("File: ").append(display(pkg, f)).append("\n");
            out.append("Size: ").append(f.length()).append("\n");
            out.append("Type: ").append(f.isDirectory() ? "directory" : "regular file").append("\n");
            out.append("Modify: ").append(new Date(f.lastModified())).append("\n");
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    private ShellCommandHandler.ShellResult mkdir(String pkg, String[] args) {
        boolean parents = false;
        List<String> paths = new ArrayList<>();
        for (String a : args) {
            if (a.equals("-p")) parents = true; else paths.add(a);
        }
        if (paths.isEmpty()) return err("mkdir: missing directory\n");
        for (String p : paths) {
            File f = resolve(pkg, p);
            if (f == null) return err("mkdir: " + p + ": path is not accessible\n");
            boolean ok = parents ? f.mkdirs() : f.mkdir();
            if (!ok && !f.isDirectory()) return err("mkdir: " + p + ": cannot create directory\n");
        }
        return ShellCommandHandler.ShellResult.ok("");
    }

    private ShellCommandHandler.ShellResult rm(String pkg, String[] args) {
        boolean recursive = false, force = false;
        List<String> paths = new ArrayList<>();
        for (String a : args) {
            if (a.startsWith("-")) {
                if (a.contains("r") || a.contains("R")) recursive = true;
                if (a.contains("f")) force = true;
            } else paths.add(a);
        }
        if (paths.isEmpty()) return err("rm: missing operand\n");
        for (String p : paths) {
            File f = resolve(pkg, p);
            if (f == null) return err("rm: " + p + ": path is not accessible\n");
            if (!f.exists()) {
                if (!force) return err("rm: " + p + ": No such file\n");
                continue;
            }
            if (f.isDirectory() && !recursive) return err("rm: " + p + ": Is a directory\n");
            if (!deleteRecursive(f)) return err("rm: " + p + ": cannot remove\n");
        }
        return ShellCommandHandler.ShellResult.ok("");
    }

    private ShellCommandHandler.ShellResult rmdir(String pkg, String[] args) {
        if (args.length == 0) return err("rmdir: missing operand\n");
        for (String p : args) {
            File f = resolve(pkg, p);
            if (f == null) return err("rmdir: " + p + ": path is not accessible\n");
            if (!f.isDirectory() || !f.delete()) return err("rmdir: " + p + ": cannot remove\n");
        }
        return ShellCommandHandler.ShellResult.ok("");
    }

    private ShellCommandHandler.ShellResult mv(String pkg, String[] args) {
        if (args.length < 2) return err("mv: missing operand\n");
        File dst = resolve(pkg, args[args.length - 1]);
        if (dst == null) return err("mv: destination is not accessible\n");
        for (int i = 0; i < args.length - 1; i++) {
            File src = resolve(pkg, args[i]);
            if (src == null) return err("mv: " + args[i] + ": path is not accessible\n");
            File target = dst.isDirectory() ? new File(dst, src.getName()) : dst;
            if (!moveOrCopy(src, target, true)) return err("mv: cannot move " + args[i] + "\n");
        }
        return ShellCommandHandler.ShellResult.ok("");
    }

    private ShellCommandHandler.ShellResult cp(String pkg, String[] args) {
        boolean recursive = false;
        List<String> paths = new ArrayList<>();
        for (String a : args) {
            if (a.equals("-r") || a.equals("-R")) recursive = true; else paths.add(a);
        }
        if (paths.size() < 2) return err("cp: missing operand\n");
        File dst = resolve(pkg, paths.get(paths.size() - 1));
        if (dst == null) return err("cp: destination is not accessible\n");
        for (int i = 0; i < paths.size() - 1; i++) {
            File src = resolve(pkg, paths.get(i));
            if (src == null) return err("cp: " + paths.get(i) + ": path is not accessible\n");
            if (src.isDirectory() && !recursive) return err("cp: " + paths.get(i) + " is a directory\n");
            File target = dst.isDirectory() ? new File(dst, src.getName()) : dst;
            if (!moveOrCopy(src, target, false)) return err("cp: cannot copy " + paths.get(i) + "\n");
        }
        return ShellCommandHandler.ShellResult.ok("");
    }

    private ShellCommandHandler.ShellResult chmod(String pkg, String[] args) {
        boolean recursive = false;
        int i = 0;
        if (args.length > 0 && args[0].equals("-R")) { recursive = true; i = 1; }
        if (args.length - i < 2) return err("chmod: usage chmod [-R] MODE PATH\n");
        int mode;
        try { mode = Integer.parseInt(args[i], 8); }
        catch (NumberFormatException e) { return err("chmod: invalid mode\n"); }
        for (int n = i + 1; n < args.length; n++) {
            File f = resolve(pkg, args[n]);
            if (f == null) return err("chmod: " + args[n] + ": path is not accessible\n");
            if (!f.exists()) return err("chmod: " + args[n] + ": No such file\n");
            applyMode(f, mode, recursive);
        }
        return ShellCommandHandler.ShellResult.ok("");
    }

    private static void applyMode(File f, int mode, boolean recursive) {
        f.setReadable((mode & 0444) != 0, false);
        f.setWritable((mode & 0222) != 0, false);
        f.setExecutable((mode & 0111) != 0, false);
        if (recursive && f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) applyMode(c, mode, true);
        }
    }

    private ShellCommandHandler.ShellResult readlink(String pkg, String[] args) {
        if (args.length == 0) return err("readlink: missing operand\n");
        StringBuilder out = new StringBuilder();
        for (String p : args) {
            File f = resolve(pkg, p);
            if (f == null) return err("readlink: " + p + ": path is not accessible\n");
            if (!f.exists()) return err("readlink: " + p + ": No such file\n");
            try { out.append(display(pkg, f.getCanonicalFile())).append("\n"); }
            catch (IOException e) { return err("readlink: " + p + ": " + e.getMessage() + "\n"); }
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    private ShellCommandHandler.ShellResult realpath(String pkg, String[] args) {
        if (args.length == 0) return err("realpath: missing operand\n");
        StringBuilder out = new StringBuilder();
        for (String p : args) {
            File f = resolve(pkg, p);
            if (f == null) return err("realpath: " + p + ": path is not accessible\n");
            try { out.append(display(pkg, f.getCanonicalFile())).append("\n"); }
            catch (IOException e) { return err("realpath: " + p + ": " + e.getMessage() + "\n"); }
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    private ShellCommandHandler.ShellResult find(String pkg, String[] args) {
        String start = ".";
        String name = null;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("-name") && i + 1 < args.length) { name = args[++i]; continue; }
            if (!args[i].startsWith("-")) start = args[i];
        }
        File root = resolve(pkg, start);
        if (root == null) return err("find: " + start + ": path is not accessible\n");
        if (!root.exists()) return err("find: " + start + ": No such file\n");
        List<String> out = new ArrayList<>();
        walk(pkg, root, start, name, out);
        StringBuilder sb = new StringBuilder();
        for (String s : out) sb.append(s).append("\n");
        return ShellCommandHandler.ShellResult.ok(sb.toString());
    }

    private void walk(String pkg, File f, String displayPath, String name, List<String> out) {
        if (out.size() >= MAX_WALK) return;
        if (name == null || f.getName().equals(name)) out.add(displayPath);
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) {
                walk(pkg, c, displayPath.endsWith("/") ? displayPath + c.getName()
                        : displayPath + "/" + c.getName(), name, out);
            }
        }
    }

    private ShellCommandHandler.ShellResult grep(String pkg, String[] args) {
        boolean lineNo = false, ignoreCase = false, invert = false, quiet = false;
        boolean countOnly = false, onlyMatching = false, fixed = false;
        int maxMatches = -1;
        String patternText = null;
        List<String> files = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a == null) continue;
            if (a.equals("--")) {
                for (int j = i + 1; j < args.length; j++) {
                    if (patternText == null) patternText = args[j];
                    else files.add(args[j]);
                }
                break;
            }
            if (a.equals("-m") || a.equals("--max-count")) {
                if (i + 1 < args.length) {
                    try { maxMatches = Integer.parseInt(args[++i]); } catch (NumberFormatException ignored) {}
                }
                continue;
            }
            if (a.equals("-e")) {
                if (i + 1 < args.length) patternText = args[++i];
                continue;
            }
            if (a.startsWith("--")) continue;
            if (a.startsWith("-") && a.length() > 1) {
                if (a.equals("-A") || a.equals("-B") || a.equals("-C")) { i++; continue; }
                for (int k = 1; k < a.length(); k++) {
                    char c = a.charAt(k);
                    switch (c) {
                        case 'n': lineNo = true; break;
                        case 'i': ignoreCase = true; break;
                        case 'v': invert = true; break;
                        case 'q': quiet = true; break;
                        case 'c': countOnly = true; break;
                        case 'o': onlyMatching = true; break;
                        case 'E': case 'e': break;
                        case 'F': fixed = true; break;
                        case 'm':
                            try {
                                String num = k + 1 < a.length() ? a.substring(k + 1) : null;
                                if (num != null && !num.isEmpty()) {
                                    maxMatches = Integer.parseInt(num);
                                    k = a.length();
                                } else if (i + 1 < args.length) {
                                    maxMatches = Integer.parseInt(args[++i]);
                                    k = a.length();
                                }
                            } catch (NumberFormatException ignored) {}
                            break;
                        default: break;
                    }
                }
                continue;
            }
            if (patternText == null) patternText = a;
            else files.add(a);
        }
        if (patternText == null) return err("grep: usage grep [options] PATTERN FILE...\n");
        Pattern pattern = Pattern.compile(fixed ? Pattern.quote(patternText) : patternText,
                ignoreCase ? Pattern.CASE_INSENSITIVE : 0);
        StringBuilder out = new StringBuilder();
        boolean matched = false;
        long totalMatches = 0;
        List<String> inputs = new ArrayList<>();
        if (files.isEmpty()) inputs.add("-");
        else inputs.addAll(files);
        for (String name : inputs) {
            String text;
            if (name.equals("-")) {
                byte[] stdin = stdinBytes();
                text = new String(stdin != null ? stdin : new byte[0],
                        java.nio.charset.StandardCharsets.UTF_8);
            } else {
                File f = resolve(pkg, name);
                if (f == null) return err("grep: " + name + ": path is not accessible\n");
                if (!f.isFile()) return err("grep: " + name + ": No such file\n");
                try {
                    text = new String(readLimited(f, MAX_READ),
                            java.nio.charset.StandardCharsets.UTF_8);
                } catch (IOException e) {
                    return err("grep: " + name + ": " + e.getMessage() + "\n");
                }
            }
            String[] lines = text.split("\n", -1);
            int lineMatches = 0;
            for (int n = 0; n < lines.length; n++) {
                if (n == lines.length - 1 && lines[n].isEmpty()) continue;
                boolean m = pattern.matcher(lines[n]).find();
                if (m == invert) continue;
                matched = true;
                lineMatches++;
                totalMatches++;
                if (quiet) return ShellCommandHandler.ShellResult.ok("");
                if (!countOnly) {
                    if (onlyMatching) {
                        java.util.regex.Matcher matcher = pattern.matcher(lines[n]);
                        while (matcher.find()) {
                            if (files.size() > 1) out.append(name).append(":");
                            out.append(matcher.group()).append("\n");
                        }
                    } else {
                        if (files.size() > 1) out.append(name).append(":");
                        if (lineNo) out.append(n + 1).append(":");
                        out.append(lines[n]).append("\n");
                    }
                }
                if (maxMatches > 0 && totalMatches >= maxMatches) break;
            }
            if (countOnly) {
                if (files.size() > 1) out.append(name).append(":");
                out.append(lineMatches).append("\n");
            }
            if (maxMatches > 0 && totalMatches >= maxMatches) break;
        }
        return new ShellCommandHandler.ShellResult(matched ? 0 : 1, out.toString(), "");
    }

    private ShellCommandHandler.ShellResult headTail(String pkg, String[] args, boolean head) {
        int count = 10;
        boolean byBytes = false;
        List<String> files = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("-n") && i + 1 < args.length) {
                try { count = Integer.parseInt(args[++i]); } catch (NumberFormatException ignored) {}
            } else if (args[i].equals("-c") && i + 1 < args.length) {
                byBytes = true;
                try { count = Integer.parseInt(args[++i]); } catch (NumberFormatException ignored) {}
            } else if (args[i].startsWith("-n") && args[i].length() > 2) {
                try { count = Integer.parseInt(args[i].substring(2)); } catch (NumberFormatException ignored) {}
            } else if (args[i].startsWith("-c") && args[i].length() > 2) {
                byBytes = true;
                try { count = Integer.parseInt(args[i].substring(2)); } catch (NumberFormatException ignored) {}
            } else if (args[i].startsWith("-") && args[i].length() > 1) {
                try { count = Integer.parseInt(args[i].substring(1)); } catch (NumberFormatException ignored) {}
            } else files.add(args[i]);
        }
        if (files.isEmpty()) files.add("-");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String p : files) {
            byte[] data;
            if (p.equals("-")) {
                byte[] stdin = stdinBytes();
                data = stdin != null ? stdin : new byte[0];
            } else {
                File f = resolve(pkg, p);
                if (f == null) return err((head ? "head" : "tail") + ": " + p
                        + ": path is not accessible\n");
                if (!f.isFile()) return err((head ? "head" : "tail") + ": " + p
                        + ": No such file\n");
                try {
                    data = readLimited(f, MAX_READ);
                } catch (IOException e) {
                    return err((head ? "head" : "tail") + ": " + p + ": " + e.getMessage() + "\n");
                }
            }
            if (byBytes) {
                int n = Math.min(count, data.length);
                if (head) out.write(data, 0, n);
                else out.write(data, data.length - n, n);
            } else {
                String text = new String(data, java.nio.charset.StandardCharsets.UTF_8);
                String[] lines = text.split("\n", -1);
                int n = lines.length;
                if (n > 0 && lines[n - 1].isEmpty()) n--;
                if (head) {
                    for (int i = 0; i < Math.min(count, n); i++) {
                        byte[] lineBytes = lines[i].getBytes(
                                java.nio.charset.StandardCharsets.UTF_8);
                        out.write(lineBytes, 0, lineBytes.length);
                        out.write('\n');
                    }
                } else {
                    for (int i = Math.max(0, n - count); i < n; i++) {
                        byte[] lineBytes = lines[i].getBytes(
                                java.nio.charset.StandardCharsets.UTF_8);
                        out.write(lineBytes, 0, lineBytes.length);
                        out.write('\n');
                    }
                }
            }
        }
        return ShellCommandHandler.ShellResult.ok(out.toByteArray());
    }

    private ShellCommandHandler.ShellResult wc(String pkg, String[] args) {
        boolean lines = false, words = false, bytes = false;
        List<String> files = new ArrayList<>();
        for (String a : args) {
            if (a.equals("-l")) lines = true;
            else if (a.equals("-w")) words = true;
            else if (a.equals("-c")) bytes = true;
            else files.add(a);
        }
        if (!lines && !words && !bytes) lines = words = bytes = true;
        if (files.isEmpty()) files.add("-");
        StringBuilder out = new StringBuilder();
        for (String p : files) {
            String text;
            long byteCount;
            if (p.equals("-")) {
                byte[] data = stdinBytes();
                if (data == null) data = new byte[0];
                byteCount = data.length;
                text = new String(data, java.nio.charset.StandardCharsets.UTF_8);
            } else {
                File f = resolve(pkg, p);
                if (f == null) return err("wc: " + p + ": path is not accessible\n");
                if (!f.isFile()) return err("wc: " + p + ": No such file\n");
                try {
                    byte[] data = readLimited(f, MAX_READ);
                    byteCount = data.length;
                    text = new String(data, java.nio.charset.StandardCharsets.UTF_8);
                } catch (IOException e) {
                    return err("wc: " + p + ": " + e.getMessage() + "\n");
                }
            }
            long lineCount = text.isEmpty() ? 0 : text.split("\n", -1).length - (text.endsWith("\n") ? 1 : 0);
            long wordCount = text.trim().isEmpty() ? 0 : text.trim().split("\\s+").length;
            List<String> parts = new ArrayList<>();
            if (lines) parts.add(Long.toString(lineCount));
            if (words) parts.add(Long.toString(wordCount));
            if (bytes) parts.add(Long.toString(byteCount));
            for (int i = 0; i < parts.size(); i++) {
                if (i > 0) out.append(" ");
                out.append(parts.get(i));
            }
            if (!p.equals("-")) out.append(" ").append(p);
            out.append("\n");
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    private ShellCommandHandler.ShellResult df(String pkg, String[] args) {
        String path = args.length > 0 ? args[0] : ".";
        File f = resolve(pkg, path);
        if (f == null) return err("df: path is not accessible\n");
        long total = f.getTotalSpace(), free = f.getFreeSpace(), usable = f.getUsableSpace();
        return ShellCommandHandler.ShellResult.ok(
                "Filesystem      1K-blocks     Used  Available Use% Mounted on\n"
                + "virtual           " + (total / 1024) + " " + ((total - free) / 1024)
                + " " + (usable / 1024) + " 0% " + display(pkg, f) + "\n");
    }

    private ShellCommandHandler.ShellResult du(String pkg, String[] args) {
        String path = args.length > 0 ? args[0] : ".";
        File f = resolve(pkg, path);
        if (f == null) return err("du: path is not accessible\n");
        if (!f.exists()) return err("du: " + path + ": No such file\n");
        return ShellCommandHandler.ShellResult.ok(duSize(f) + "\t" + display(pkg, f) + "\n");
    }

    private static long duSize(File f) {
        if (f.isFile()) return f.length();
        long total = 0;
        File[] children = f.listFiles();
        if (children != null) for (File c : children) total += duSize(c);
        return total;
    }

    private ShellCommandHandler.ShellResult ps() {
        List<String> procs = activities.runningProcesses();
        StringBuilder out = new StringBuilder("USER           PID  PPID     VSIZE  RSS     WCHAN    PC         NAME\n");
        for (String line : procs) {
            String[] p = line.split(" ");
            if (p.length >= 3) out.append("u0_a").append(p.length > 1 ? p[1] : "0")
                    .append(" ").append(p[0]).append(" 0 0 0 0 0 ").append(p[2]).append("\n");
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    private ShellCommandHandler.ShellResult pidof(String pkg, String[] args) {
        if (args.length == 0) return err("pidof: missing name\n");
        StringBuilder out = new StringBuilder();
        for (String line : activities.runningProcesses()) {
            String[] p = line.split(" ");
            if (p.length >= 3 && p[2].equals(args[0])) out.append(p[0]).append(" ");
        }
        if (out.length() == 0) return new ShellCommandHandler.ShellResult(1, "", "");
        out.setLength(out.length() - 1);
        return ShellCommandHandler.ShellResult.ok(out.toString() + "\n");
    }

    private ShellCommandHandler.ShellResult kill(String pkg, String[] args) {
        List<String> pids = new ArrayList<>();
        for (String a : args) if (!a.startsWith("-")) pids.add(a);
        if (pids.isEmpty()) return err("kill: missing pid\n");
        for (String pid : pids) {
            String procName = null;
            for (String line : activities.runningProcesses()) {
                String[] p = line.split(" ");
                if (p.length >= 3 && p[0].equals(pid)) { procName = p[2]; break; }
            }
            if (procName == null) return err("kill: " + pid + ": no such virtual process\n");
            String base = procName;
            int colon = base.indexOf(':');
            if (colon > 0) base = base.substring(0, colon);
            activities.forceStop(pkg, base);
        }
        return ShellCommandHandler.ShellResult.ok("");
    }

    private ShellCommandHandler.ShellResult uname(String[] args) {
        if (args.length > 0 && args[0].contains("a")) {
            return ShellCommandHandler.ShellResult.ok(
                    "Linux localhost 4.14.0 #1 SMP PREEMPT virtual-container\n");
        }
        return ShellCommandHandler.ShellResult.ok("Linux\n");
    }

    private ShellCommandHandler.ShellResult date(String[] args) {
        String fmt = "EEE MMM dd HH:mm:ss zzz yyyy";
        if (args.length > 1 && args[0].equals("+")) fmt = args[1];
        else if (args.length > 0 && args[0].startsWith("+")) fmt = args[0].substring(1);
        return ShellCommandHandler.ShellResult.ok(
                new SimpleDateFormat(fmt, Locale.US).format(new Date()) + "\n");
    }

    private ShellCommandHandler.ShellResult sleep(String[] args) {
        if (args.length == 0) return err("sleep: missing operand\n");
        try {
            double seconds = Double.parseDouble(args[0]);
            long ms = Math.max(0, Math.min(60000L, (long) (seconds * 1000)));
            Thread.sleep(ms);
            return ShellCommandHandler.ShellResult.ok("");
        } catch (NumberFormatException e) {
            return err("sleep: invalid time\n");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return err("sleep: interrupted\n");
        }
    }

    private ShellCommandHandler.ShellResult test(String pkg, String[] args, boolean bracket) {
        List<String> a = new ArrayList<>(Arrays.asList(args));
        if (bracket) {
            if (a.isEmpty() || !a.get(a.size() - 1).equals("]"))
                return err("[: missing ]\n");
            a.remove(a.size() - 1);
        }
        if (a.isEmpty()) return new ShellCommandHandler.ShellResult(1, "", "");
        if (a.size() == 1) {
            return new ShellCommandHandler.ShellResult(a.get(0).isEmpty() ? 1 : 0, "", "");
        }
        if (a.size() == 2) {
            String op = a.get(0), value = a.get(1);
            switch (op) {
                case "-n": return result(!value.isEmpty());
                case "-z": return result(value.isEmpty());
                case "-e": case "-a": return result(statFlag(pkg, value, 0));
                case "-f": return result(statFlag(pkg, value, 1));
                case "-d": return result(statFlag(pkg, value, 2));
                case "-s": return result(statFlag(pkg, value, 3));
                case "-r": return result(statFlag(pkg, value, 4));
                case "-w": return result(statFlag(pkg, value, 5));
                case "-x": return result(statFlag(pkg, value, 6));
                default: return result(false);
            }
        }
        if (a.size() >= 3) {
            String x = a.get(0), op = a.get(1), y = a.get(2);
            switch (op) {
                case "=": return result(x.equals(y));
                case "!=": return result(!x.equals(y));
                case "-eq": case "-ne": case "-lt": case "-le": case "-gt": case "-ge":
                    try {
                        long l = Long.parseLong(x), r = Long.parseLong(y);
                        switch (op) {
                            case "-eq": return result(l == r);
                            case "-ne": return result(l != r);
                            case "-lt": return result(l < r);
                            case "-le": return result(l <= r);
                            case "-gt": return result(l > r);
                            default: return result(l >= r);
                        }
                    } catch (NumberFormatException e) { return result(false); }
                default: return result(false);
            }
        }
        return result(false);
    }

    private boolean statFlag(String pkg, String path, int which) {
        File f = resolve(pkg, path);
        if (f == null) return false;
        switch (which) {
            case 0: return f.exists();
            case 1: return f.isFile();
            case 2: return f.isDirectory();
            case 3: return f.exists() && f.length() > 0;
            case 4: return f.canRead();
            case 5: return f.canWrite();
            default: return f.canExecute();
        }
    }

    private static ShellCommandHandler.ShellResult result(boolean b) {
        return new ShellCommandHandler.ShellResult(b ? 0 : 1, "", "");
    }

    private ShellCommandHandler.ShellResult printf(String[] args) {
        if (args.length == 0) return ShellCommandHandler.ShellResult.ok("");
        String fmt = args[0].replace("\\n", "\n").replace("\\t", "\t").replace("\\r", "\r");
        StringBuilder out = new StringBuilder();
        int argi = 1;
        for (int i = 0; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c == '%' && i + 1 < fmt.length()) {
                char n = fmt.charAt(++i);
                if (n == '%') out.append('%');
                else {
                    String value = argi < args.length ? args[argi++] : "";
                    if (n == 'd') {
                        try { out.append(Long.parseLong(value)); } catch (NumberFormatException e) { out.append(0); }
                    } else out.append(value);
                }
            } else out.append(c);
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    private static boolean deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) if (!deleteRecursive(c)) return false;
        }
        return f.delete();
    }

    private static boolean moveOrCopy(File src, File dst, boolean move) {
        try {
            if (src.isDirectory()) {
                if (!dst.exists() && !dst.mkdirs()) return false;
                File[] children = src.listFiles();
                if (children != null) for (File c : children) {
                    if (!moveOrCopy(c, new File(dst, c.getName()), move)) return false;
                }
                return move ? deleteRecursive(src) : true;
            }
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (move) {
                if (dst.exists()) dst.delete();
                if (src.renameTo(dst)) return true;
            }
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            if (move) src.delete();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static byte[] readLimited(File f, int max) throws IOException {
        try (FileInputStream in = new FileInputStream(f);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                if (total + n > max) {
                    out.write(buf, 0, max - total);
                    break;
                }
                out.write(buf, 0, n);
                total += n;
            }
            return out.toByteArray();
        }
    }

    private static ShellCommandHandler.ShellResult err(String s) {
        return ShellCommandHandler.ShellResult.error(s);
    }

}

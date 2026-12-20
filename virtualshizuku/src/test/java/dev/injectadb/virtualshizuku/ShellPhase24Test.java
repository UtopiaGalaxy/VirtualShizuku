package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Plain-main tests for phase 2.4: shell interpreter, processes, chunked transfer. */
public final class ShellPhase24Test {
    static int failures = 0;

    static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) throws Exception {
        File containerRoot = Files.createTempDirectory("vshizuku-p24-container").toFile();
        File externalRoot = Files.createTempDirectory("vshizuku-p24-external").toFile();
        new File(containerRoot, "data/local/tmp").mkdirs();
        new File(containerRoot, "virt").mkdirs();
        FakeContainer container = new FakeContainer(containerRoot, externalRoot);
        RecordingPolicy allowAll = new RecordingPolicy(false, false);
        VirtualShell.DeviceSink device = new VirtualShell.DeviceSink() {
            @Override public ShellCommandHandler.ShellResult input(String[] a) {
                return ShellCommandHandler.ShellResult.ok("input\n");
            }
            @Override public ShellCommandHandler.ShellResult screencap(String[] a) {
                return ShellCommandHandler.ShellResult.ok("png\n");
            }
            @Override public ShellCommandHandler.ShellResult uiDump(String[] a) {
                return ShellCommandHandler.ShellResult.ok("<hierarchy/>\n");
            }
        };
        VirtualShell shell = new VirtualShell(container, allowAll, device);

        check("deviceSink accessor returns sink", shell.deviceSink() == device);
        List<String> commands = shell.supportedCommands();
        check("transfer commands are registered",
                commands.contains("push") && commands.contains("pull")
                        && commands.contains("sync") && commands.contains("external-root"));
        check("fileTransfer accessor", shell.fileTransfer() != null);

        // ------------------------------------------------------------
        // Environment, variables, quoting, operators
        // ------------------------------------------------------------
        ShellCommandHandler.ShellResult r;

        r = shell.execute("x", "FOO=bar; echo $FOO");
        check("bare assignment + unquoted expansion",
                r.exitCode == 0 && r.stdout.equals("bar\n"));

        r = shell.execute("x", "export FOO=bar; echo '$FOO' \"$FOO\" ${FOO}");
        check("single quotes suppress expansion, double quotes expand",
                r.stdout.equals("$FOO bar bar\n"));

        r = shell.execute("x", "echo 'a b' \"c d\"");
        check("quoted arguments", r.stdout.equals("a b c d\n"));

        r = shell.execute("x", "echo a\\ b");
        check("backslash escape", r.stdout.equals("a b\n"));

        r = shell.execute("x", "echo \"a  b\"");
        check("double quotes preserve spaces", r.stdout.equals("a  b\n"));

        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("CUSTOM", "from-env");
        r = shell.execute("x", "echo $CUSTOM ${CUSTOM}", null, null, env);
        check("provided env map expands", r.stdout.equals("from-env from-env\n"));

        r = shell.execute("x", "env");
        check("default env has PATH/HOME/TMPDIR/USER/SHELL",
                r.stdout.contains("PATH=/system/bin:/system/xbin\n")
                        && r.stdout.contains("HOME=/data/local/tmp\n")
                        && r.stdout.contains("TMPDIR=/data/local/tmp\n")
                        && r.stdout.contains("USER=shell\n")
                        && r.stdout.contains("SHELL=/system/bin/sh\n"));

        r = shell.execute("x", "env", null, null, env);
        check("provided env merges with defaults",
                r.stdout.contains("CUSTOM=from-env\n")
                        && r.stdout.contains("PATH=/system/bin:/system/xbin\n"));

        r = shell.execute("x", "export GREET=hi; env");
        check("export adds variable to env",
                r.exitCode == 0 && r.stdout.contains("GREET=hi\n"));

        r = shell.execute("x", "X=temp env; echo \"[$X]\"");
        check("assignment prefix applies only to that command",
                r.stdout.contains("X=temp\n") && r.stdout.endsWith("[]\n"));

        r = shell.execute("x", "X=bare; echo \"[$X]\"");
        check("bare assignment persists in the line",
                r.stdout.equals("[bare]\n"));

        r = shell.execute("x", "export U=1; unset U; echo \"[$U]\"");
        check("unset removes variable", r.stdout.equals("[]\n"));
        r = shell.execute("x", "export U=1; unset U; env");
        check("unset removes exported variable", !r.stdout.contains("U=1\n"));

        r = shell.execute("x", "echo \"[$UNDEFINED]\"");
        check("undefined variable expands empty", r.stdout.equals("[]\n"));

        r = shell.execute("x", "echo $?");
        check("initial $? is 0", r.stdout.equals("0\n"));

        r = shell.execute("x", "false; echo $?");
        check("$? reflects failed command", r.stdout.equals("1\n"));

        r = shell.execute("x", "true; echo $?");
        check("$? reflects successful command", r.stdout.equals("0\n"));

        r = shell.execute("x", "frobnicate; echo $?");
        check("$? reflects unknown command status",
                r.stdout.equals("127\n") && r.stderr.contains("Unsupported"));

        r = shell.execute("x", "echo -n no-newline");
        check("echo -n suppresses newline", r.stdout.equals("no-newline"));

        r = shell.execute("x", ": ; echo $?");
        check("colon builtin succeeds", r.stdout.equals("0\n"));

        r = shell.execute("x", "true && echo yes");
        check("&& runs on success", r.exitCode == 0 && r.stdout.equals("yes\n"));

        r = shell.execute("x", "false && echo no; echo after");
        check("&& short-circuits", r.stdout.equals("after\n"));

        r = shell.execute("x", "false || echo fallback");
        check("|| runs on failure", r.exitCode == 0 && r.stdout.equals("fallback\n"));

        r = shell.execute("x", "true || echo no; echo done");
        check("|| short-circuits", r.stdout.equals("done\n"));

        r = shell.execute("x", "false && echo no || echo recovered");
        check("&& / || combination", r.stdout.equals("recovered\n"));

        r = shell.execute("x", "echo one; echo two");
        check("semicolon sequence", r.stdout.equals("one\ntwo\n"));

        r = shell.execute("x", "echo one\necho two");
        check("newline sequence", r.stdout.equals("one\ntwo\n"));

        r = shell.execute("x", "echo one # trailing comment\necho two");
        check("comments at token boundaries", r.stdout.equals("one\ntwo\n"));

        r = shell.execute("x", "echo foo#bar");
        check("# inside a word is literal", r.stdout.equals("foo#bar\n"));

        r = shell.execute("x", "echo 'a # b'");
        check("# inside quotes is literal", r.stdout.equals("a # b\n"));

        r = shell.execute("x", "echo $? # no error");
        check("comment after expansion", r.stdout.equals("0\n"));

        r = shell.execute("x", "echo before; exit 5; echo after");
        check("exit builtin stops execution and sets code",
                r.exitCode == 5 && r.stdout.equals("before\n"));

        r = shell.execute("x", "sleep 1 & echo hi");
        check("background operator reports unsupported without hanging",
                r.exitCode != 0 && r.stderr.contains("not supported")
                        && r.stdout.equals("hi\n"));

        // ------------------------------------------------------------
        // cwd, cd, pwd
        // ------------------------------------------------------------
        r = shell.execute("x", "pwd");
        check("default cwd is /data/local/tmp", r.stdout.equals("/data/local/tmp\n"));

        r = shell.execute("x", "echo relcontent > rel.txt; cat rel.txt");
        check("relative file ops use default cwd",
                r.exitCode == 0 && r.stdout.equals("relcontent\n")
                        && new File(containerRoot, "data/local/tmp/rel.txt").isFile());

        r = shell.execute("x", "mkdir -p a/b; cd a; pwd; cd b; pwd");
        check("cd relative and pwd",
                r.exitCode == 0 && r.stdout.equals(
                        "/data/local/tmp/a\n/data/local/tmp/a/b\n"));

        r = shell.execute("x", "cd /data/local/tmp/a/b; cd ..; pwd");
        check("cd .. and absolute cd", r.stdout.equals("/data/local/tmp/a\n"));

        r = shell.execute("x", "cd /data/local/tmp/a/./b/../b; pwd");
        check("pwd normalises . and .. lexically",
                r.stdout.equals("/data/local/tmp/a/b\n"));

        r = shell.execute("x", "cd /data/local/tmp/a; cd; pwd");
        check("cd with no args goes to HOME",
                r.stdout.equals("/data/local/tmp\n"));

        Map<String, String> homeEnv = new LinkedHashMap<String, String>();
        homeEnv.put("HOME", "/data/local/tmp/a");
        r = shell.execute("x", "cd; pwd", null, null, homeEnv);
        check("cd uses HOME from env", r.stdout.equals("/data/local/tmp/a\n"));

        r = shell.execute("x", "cd /does/not/exist");
        check("invalid cd fails with error",
                r.exitCode != 0 && r.stderr.contains("No such file"));

        r = shell.execute("x", "cd /data/local/tmp; cd /does/not/exist; pwd");
        check("failed cd keeps previous cwd",
                r.stdout.equals("/data/local/tmp\n") && r.stderr.contains("No such file"));

        r = shell.execute("x", "echo filecontent > /data/local/tmp/plain.txt; cd /data/local/tmp/plain.txt");
        check("cd to a file fails with Not a directory",
                r.exitCode != 0 && r.stderr.contains("Not a directory"));

        // ------------------------------------------------------------
        // Pipes and redirections
        // ------------------------------------------------------------
        r = shell.execute("x", "printf 'a\\nb\\n' | grep b | wc -l");
        check("three-stage pipeline", r.exitCode == 0 && r.stdout.equals("1\n"));

        r = shell.execute("x", "echo hi | cat");
        check("pipeline feeds stdin", r.stdout.equals("hi\n"));

        r = shell.execute("x", "false | true");
        check("pipeline exit code is last stage (success)", r.exitCode == 0);

        r = shell.execute("x", "true | false");
        check("pipeline exit code is last stage (failure)", r.exitCode == 1);

        r = shell.execute("x", "printf 'a\\nb\\n' | grep z");
        check("pipeline exit 1 propagates", r.exitCode == 1);

        r = shell.execute("x", "printf 'a\\nb\\n' | grep z; echo $?");
        check("$? after pipeline", r.stdout.equals("1\n"));

        r = shell.execute("x", "frobnicate | cat");
        check("earlier pipeline stage stderr passes through",
                r.exitCode == 0 && r.stderr.contains("Unsupported"));

        r = shell.execute("x", "echo hi > /data/local/tmp/out.txt");
        check("output redirection",
                r.exitCode == 0 && r.stdout.isEmpty() && readFile(
                        new File(containerRoot, "data/local/tmp/out.txt")).equals("hi\n"));

        r = shell.execute("x", "echo more >> /data/local/tmp/out.txt");
        check("append redirection",
                r.exitCode == 0 && readFile(
                        new File(containerRoot, "data/local/tmp/out.txt"))
                        .equals("hi\nmore\n"));

        r = shell.execute("x", "cat < /data/local/tmp/out.txt");
        check("input redirection", r.stdout.equals("hi\nmore\n"));

        r = shell.execute("x", "cat < /does/not/exist.txt");
        check("missing input redirection fails",
                r.exitCode == 1 && r.stdout.isEmpty()
                        && r.stderr.contains("No such file"));

        r = shell.execute("x", "echo hi > /data/local/tmp/missingdir/x.txt");
        check("failed output redirection exit 1",
                r.exitCode == 1 && r.stdout.isEmpty()
                        && r.stderr.contains("No such file"));

        r = shell.execute("x", "frobnicate 2> /data/local/tmp/err.txt");
        check("2> redirects stderr to file",
                r.exitCode == 127 && r.stdout.isEmpty() && r.stderr.isEmpty()
                        && readFile(new File(containerRoot, "data/local/tmp/err.txt"))
                        .contains("Unsupported"));

        r = shell.execute("x", "frobnicate 2>&1");
        check("2>&1 merges stderr into stdout",
                r.exitCode == 127 && r.stderr.isEmpty()
                        && r.stdout.contains("Unsupported"));

        r = shell.execute("x", "frobnicate > /data/local/tmp/order1.txt 2>&1");
        check("redirection order: >file 2>&1 captures both",
                r.exitCode == 127 && r.stdout.isEmpty() && r.stderr.isEmpty()
                        && readFile(new File(containerRoot, "data/local/tmp/order1.txt"))
                        .contains("Unsupported"));

        r = shell.execute("x", "frobnicate 2>&1 > /data/local/tmp/order2.txt");
        check("redirection order: 2>&1 >file keeps stderr on stdout",
                r.exitCode == 127 && r.stdout.contains("Unsupported")
                        && r.stderr.isEmpty()
                        && !readFile(new File(containerRoot, "data/local/tmp/order2.txt"))
                        .contains("Unsupported"));

        r = shell.execute("x", "frobnicate &> /data/local/tmp/both.txt");
        check("&> captures stdout and stderr",
                r.exitCode == 127 && r.stdout.isEmpty() && r.stderr.isEmpty()
                        && readFile(new File(containerRoot, "data/local/tmp/both.txt"))
                        .contains("Unsupported"));

        r = shell.execute("x", "echo line &>> /data/local/tmp/both.txt");
        check("&>> appends",
                r.exitCode == 0 && readFile(
                        new File(containerRoot, "data/local/tmp/both.txt"))
                        .endsWith("line\n"));

        long errLenBefore = new File(containerRoot, "data/local/tmp/err.txt").length();
        r = shell.execute("x", "frobnicate 2>> /data/local/tmp/err.txt");
        check("2>> appends stderr to file",
                r.exitCode == 127 && r.stdout.isEmpty() && r.stderr.isEmpty()
                        && new File(containerRoot, "data/local/tmp/err.txt").length()
                        > errLenBefore);

        r = shell.execute("x", "echo toerr 1>&2");
        check("1>&2 redirects stdout to stderr",
                r.exitCode == 0 && r.stdout.isEmpty() && r.stderr.equals("toerr\n"));

        r = shell.execute("x", "sh -c 'echo nested >&2' 2> /data/local/tmp/nested-err.txt; "
                + "cat /data/local/tmp/nested-err.txt");
        check("nested sh -c respects outer redirection",
                r.exitCode == 0 && r.stdout.equals("nested\n") && r.stderr.isEmpty());

        r = shell.execute("x", "sh -c 'echo inner; exit 4'; echo $?");
        check("nested sh -c propagates its exit code",
                r.exitCode == 0 && r.stdout.equals("inner\n4\n"));

        r = shell.execute("x", "cd /data/local/tmp; "
                + "printf 'a\\nb\\nc\\n' > p24.txt; cat p24.txt | grep b; "
                + "echo more >> p24.txt; cat p24.txt | wc -l; "
                + "cat < p24.txt | tail -n 1; "
                + "sh -c 'echo bad >&2' 2>err24.txt; cat err24.txt; "
                + "false; echo $?; true && echo ok || echo no");
        check("combined script semantics",
                r.exitCode == 0 && r.stderr.isEmpty()
                        && r.stdout.equals("b\n4\nmore\nbad\n1\nok\n"));

        r = shell.execute("x", "echo hi 2>&1 > /data/local/tmp/stdoutonly.txt");
        check("stdout redirection after 2>&1",
                r.exitCode == 0 && r.stdout.isEmpty() && r.stderr.isEmpty()
                        && readFile(new File(containerRoot, "data/local/tmp/stdoutonly.txt"))
                        .equals("hi\n"));

        r = shell.execute("x", "echo hidden >/dev/null; echo visible");
        check("/dev/null redirection discards output",
                r.exitCode == 0 && r.stdout.equals("visible\n"));

        // ------------------------------------------------------------
        // Execution overloads (argv, env, cwd)
        // ------------------------------------------------------------
        r = shell.executeArgs("x", new String[]{"echo", "a b"});
        check("executeArgs preserves one argument with spaces",
                r.exitCode == 0 && r.stdout.equals("a b\n"));

        r = shell.executeArgs("x", new String[]{"pwd"}, null, "/data/local/tmp/a");
        check("executeArgs cwd overload", r.stdout.equals("/data/local/tmp/a\n"));

        r = shell.executeArgs("x", new String[]{"echo", "$FOO"}, null, null, env);
        check("executeArgs does not re-expand argv", r.stdout.equals("$FOO\n"));

        r = shell.executeArgs("x", new String[]{"env"}, null, null, env);
        check("executeArgs env overload",
                r.stdout.contains("CUSTOM=from-env\n"));

        r = shell.execute("x", "echo $?");
        check("each execute() starts a fresh session", r.stdout.equals("0\n"));

        // ------------------------------------------------------------
        // Policy enforcement
        // ------------------------------------------------------------
        RecordingPolicy probe = new RecordingPolicy(false, false);
        VirtualShell probeShell = new VirtualShell(container, probe, device);
        check("checkPolicy allows and audits",
                probeShell.checkPolicy("x", Capability.FILE_ACCESS, "probe-allow")
                        && probe.saw(Capability.FILE_ACCESS));

        RecordingPolicy denyFile = new RecordingPolicy(true, false);
        VirtualShell guardedFile = new VirtualShell(container, denyFile, device);
        r = guardedFile.execute("x", "echo hi > /data/local/tmp/deny.txt");
        check("policy denies redirection",
                r.exitCode == 1 && r.stderr.contains("Permission denied")
                        && !new File(containerRoot, "data/local/tmp/deny.txt").exists());
        check("redirection policy audit records FILE_ACCESS",
                denyFile.saw(Capability.FILE_ACCESS));
        check("checkPolicy returns false on deny",
                !guardedFile.checkPolicy("x", Capability.FILE_ACCESS, "probe-deny"));

        r = guardedFile.execute("x", "echo allowed");
        check("builtin allowed when only FILE_ACCESS denied",
                r.exitCode == 0 && r.stdout.equals("allowed\n"));

        r = guardedFile.execute("x", "ls /data/local/tmp");
        check("policy denies file command",
                r.exitCode != 0 && r.stderr.contains("Permission denied"));

        r = guardedFile.execute("x", "push src.txt /data/local/tmp/x.txt");
        check("policy denies transfer command",
                r.exitCode != 0 && r.stderr.contains("Permission denied"));

        r = guardedFile.execute("x", "cd /data/local/tmp");
        check("policy denies cd when FILE_ACCESS is denied",
                r.exitCode != 0 && r.stderr.contains("Permission denied"));

        RecordingPolicy denyShell = new RecordingPolicy(false, true);
        VirtualShell guardedShell = new VirtualShell(container, denyShell, device);
        r = guardedShell.execute("x", "echo hi");
        check("policy denies builtin command",
                r.exitCode != 0 && r.stderr.contains("Permission denied"));
        r = guardedShell.execute("x", "frobnicate");
        check("policy denies unknown command",
                r.exitCode != 0 && r.stderr.contains("Permission denied")
                        && !r.stderr.contains("Unsupported"));

        // ------------------------------------------------------------
        // Chunked file transfer sessions
        // ------------------------------------------------------------
        VirtualFileTransfer transfer = shell.fileTransfer();
        byte[] big = new byte[1024 * 1024 + 123];
        for (int i = 0; i < big.length; i++) big[i] = (byte) (i * 31 + 7);

        VirtualFileTransfer.PushSession push =
                transfer.openPush("x", "/virt/big.bin", false);
        boolean oversizedRejected = false;
        try {
            push.write(new byte[VirtualFileTransfer.MAX_CHUNK_SIZE + 1]);
        } catch (IllegalArgumentException e) {
            oversizedRejected = true;
        }
        check("PushSession rejects oversized chunk", oversizedRejected);

        long pushed = 0;
        for (int off = 0; off < big.length; off += VirtualFileTransfer.MAX_CHUNK_SIZE) {
            int len = Math.min(VirtualFileTransfer.MAX_CHUNK_SIZE, big.length - off);
            byte[] chunk = Arrays.copyOfRange(big, off, off + len);
            int n = push.write(chunk);
            if (n != len) {
                check("PushSession.write returns bytes written", false);
            }
            pushed += n;
        }
        long finished = push.finish();
        check("PushSession finish returns bytes written",
                pushed == big.length && finished == big.length);
        File bigHost = new File(containerRoot, "virt/big.bin");
        check("pushed large file content matches",
                bigHost.isFile() && bigHost.length() == big.length
                        && Arrays.equals(Files.readAllBytes(bigHost.toPath()), big));
        boolean writeAfterFinishRejected = false;
        try {
            push.write(new byte[]{1});
        } catch (IllegalArgumentException e) {
            writeAfterFinishRejected = true;
        }
        check("PushSession rejects write after finish", writeAfterFinishRejected);

        VirtualFileTransfer.PullSession pull = transfer.openPull("x", "/virt/big.bin");
        check("PullSession size", pull.size() == big.length);
        boolean badMaxRejected = false;
        try {
            pull.read(0);
        } catch (IllegalArgumentException e) {
            badMaxRejected = true;
        }
        boolean hugeMaxRejected = false;
        try {
            pull.read(VirtualFileTransfer.MAX_CHUNK_SIZE + 1);
        } catch (IllegalArgumentException e) {
            hugeMaxRejected = true;
        }
        check("PullSession validates maxLen", badMaxRejected && hugeMaxRejected);
        ByteArrayOutputStream pulledBytes = new ByteArrayOutputStream();
        while (true) {
            byte[] chunk = pull.read(VirtualFileTransfer.MAX_CHUNK_SIZE);
            if (chunk.length == 0) break;
            pulledBytes.write(chunk);
        }
        pull.close();
        check("pull roundtrip matches pushed bytes",
                Arrays.equals(pulledBytes.toByteArray(), big));
        boolean readAfterCloseRejected = false;
        try {
            pull.read(1);
        } catch (IllegalArgumentException e) {
            readAfterCloseRejected = true;
        }
        check("PullSession rejects read after close", readAfterCloseRejected);
        pull.close();

        // abort semantics
        VirtualFileTransfer.PushSession aborted =
                transfer.openPush("x", "/virt/aborted.bin", false);
        aborted.write("junk".getBytes(StandardCharsets.UTF_8));
        aborted.abort();
        check("PushSession.abort discards new file",
                !new File(containerRoot, "virt/aborted.bin").exists());

        shell.execute("x", "printf 'keep' > /virt/keep.txt");
        VirtualFileTransfer.PushSession abortedOverwrite =
                transfer.openPush("x", "/virt/keep.txt", false);
        abortedOverwrite.write("new".getBytes(StandardCharsets.UTF_8));
        abortedOverwrite.abort();
        check("PushSession.abort leaves existing target untouched",
                readFile(new File(containerRoot, "virt/keep.txt")).equals("keep"));

        shell.execute("x", "printf 'hello' > /virt/app.txt");
        VirtualFileTransfer.PushSession append =
                transfer.openPush("x", "/virt/app.txt", true);
        append.write("world".getBytes(StandardCharsets.UTF_8));
        long appended = append.finish();
        check("append push writes to end of existing file",
                appended == 5 && readFile(new File(containerRoot, "virt/app.txt"))
                        .equals("helloworld"));
        VirtualFileTransfer.PushSession appendAbort =
                transfer.openPush("x", "/virt/app.txt", true);
        appendAbort.write("XXX".getBytes(StandardCharsets.UTF_8));
        appendAbort.abort();
        check("append abort rolls back appended bytes",
                readFile(new File(containerRoot, "virt/app.txt")).equals("helloworld"));

        // listTree
        shell.execute("x", "mkdir -p /virt/tree/sub; printf 'abc' > /virt/tree/a.txt; "
                + "printf '12345' > /virt/tree/sub/b.txt");
        String[] tree = transfer.listTree("x", "/virt/tree");
        check("listTree returns sorted recursive entries",
                tree.length == 3
                        && tree[0].equals("F\t/virt/tree/a.txt\t3")
                        && tree[1].equals("D\t/virt/tree/sub\t0")
                        && tree[2].equals("F\t/virt/tree/sub/b.txt\t5"));
        boolean missingTreeRejected = false;
        try {
            transfer.listTree("x", "/virt/tree-missing");
        } catch (IllegalArgumentException e) {
            missingTreeRejected = true;
        }
        boolean fileTreeRejected = false;
        try {
            transfer.listTree("x", "/virt/tree/a.txt");
        } catch (IllegalArgumentException e) {
            fileTreeRejected = true;
        }
        check("listTree rejects missing/file paths",
                missingTreeRejected && fileTreeRejected);

        boolean badPushPathRejected = false;
        try {
            transfer.openPush("x", "/virt/no-such-dir/f.bin", false);
        } catch (IllegalArgumentException e) {
            badPushPathRejected = true;
        }
        boolean badPullPathRejected = false;
        try {
            transfer.openPull("x", "/virt/no-such-file.bin");
        } catch (IllegalArgumentException e) {
            badPullPathRejected = true;
        }
        boolean dirPullRejected = false;
        try {
            transfer.openPull("x", "/virt/tree");
        } catch (IllegalArgumentException e) {
            dirPullRejected = true;
        }
        check("sessions reject invalid container paths",
                badPushPathRejected && badPullPathRejected && dirPullRejected);

        // ------------------------------------------------------------
        // Shell push / pull / sync / external-root
        // ------------------------------------------------------------
        File srcDir = new File(externalRoot, "src");
        srcDir.mkdirs();
        writeFile(new File(srcDir, "small.txt"), "external hello\n");
        File syncDir = new File(externalRoot, "syncsrc");
        new File(syncDir, "sub").mkdirs();
        writeFile(new File(syncDir, "a.txt"), "alpha");
        writeFile(new File(syncDir, "sub/b.txt"), "beta");

        r = shell.execute("x", "push src/small.txt /data/local/tmp/small.txt");
        check("push single file",
                r.exitCode == 0 && r.stdout.contains("1 file(s), 15 byte(s)")
                        && readFile(new File(containerRoot, "data/local/tmp/small.txt"))
                        .equals("external hello\n"));

        r = shell.execute("x", "push src/small.txt relpush.txt");
        check("push relative container path uses cwd",
                r.exitCode == 0
                        && readFile(new File(containerRoot, "data/local/tmp/relpush.txt"))
                        .equals("external hello\n"));

        r = shell.execute("x", "push src /data/local/tmp/dir-no-r");
        check("push directory without -r fails",
                r.exitCode != 0 && r.stderr.contains("directory"));

        r = shell.execute("x", "push -r syncsrc /data/local/tmp/dirTarget");
        check("push -r copies directory recursively",
                r.exitCode == 0
                        && readFile(new File(containerRoot, "data/local/tmp/dirTarget/a.txt"))
                        .equals("alpha")
                        && readFile(new File(containerRoot,
                        "data/local/tmp/dirTarget/sub/b.txt")).equals("beta"));

        r = shell.execute("x", "pull /data/local/tmp/dirTarget pulled-no-r");
        check("pull directory without -r fails",
                r.exitCode != 0 && r.stderr.contains("directory"));

        r = shell.execute("x", "pull /data/local/tmp/small.txt pulled/small-copy.txt");
        check("pull single file creates parent directories",
                r.exitCode == 0
                        && readFile(new File(externalRoot, "pulled/small-copy.txt"))
                        .equals("external hello\n"));

        r = shell.execute("x", "pull /data/local/tmp/missing.bin pulled/missing.bin");
        check("pull missing container file fails",
                r.exitCode != 0 && r.stderr.contains("No such file"));

        r = shell.execute("x", "push missing-ext.txt /data/local/tmp/x.txt");
        check("push missing external file fails",
                r.exitCode != 0 && r.stderr.contains("No such file"));

        r = shell.execute("x", "pull -r /data/local/tmp/dirTarget pulledTree");
        check("pull -r copies directory recursively",
                r.exitCode == 0
                        && readFile(new File(externalRoot, "pulledTree/a.txt"))
                        .equals("alpha")
                        && readFile(new File(externalRoot, "pulledTree/sub/b.txt"))
                        .equals("beta"));

        // large file via shell commands
        File bigExt = new File(externalRoot, "big-ext.bin");
        writeBytes(bigExt, big);
        r = shell.execute("x", "push big-ext.bin /data/local/tmp/big-pushed.bin");
        check("shell push handles chunked 1MB file",
                r.exitCode == 0
                        && Arrays.equals(Files.readAllBytes(new File(containerRoot,
                        "data/local/tmp/big-pushed.bin").toPath()), big));
        r = shell.execute("x", "pull /data/local/tmp/big-pushed.bin big-pulled.bin");
        check("shell pull handles chunked 1MB file",
                r.exitCode == 0
                        && Arrays.equals(Files.readAllBytes(
                        new File(externalRoot, "big-pulled.bin").toPath()), big));

        // sync external -> container
        r = shell.execute("x", "sync");
        check("sync with no args is a no-op success",
                r.exitCode == 0 && r.stdout.isEmpty());
        r = shell.execute("x", "sync syncsrc /data/local/tmp/syncTarget");
        check("sync external -> container copies tree",
                r.exitCode == 0 && r.stdout.contains("sync: complete")
                        && readFile(new File(containerRoot, "data/local/tmp/syncTarget/a.txt"))
                        .equals("alpha")
                        && readFile(new File(containerRoot,
                        "data/local/tmp/syncTarget/sub/b.txt")).equals("beta"));
        writeFile(new File(syncDir, "a.txt"), "alpha2");
        r = shell.execute("x", "sync syncsrc /data/local/tmp/syncTarget");
        check("sync overwrites changed files",
                r.exitCode == 0
                        && readFile(new File(containerRoot, "data/local/tmp/syncTarget/a.txt"))
                        .equals("alpha2"));

        r = shell.execute("x", "sync --pull /data/local/tmp/syncTarget pulledSync");
        check("sync --pull container -> external copies tree",
                r.exitCode == 0 && r.stdout.contains("sync: complete")
                        && readFile(new File(externalRoot, "pulledSync/a.txt"))
                        .equals("alpha2")
                        && readFile(new File(externalRoot, "pulledSync/sub/b.txt"))
                        .equals("beta"));

        r = shell.execute("x", "external-root");
        check("external-root prints display path",
                r.exitCode == 0 && r.stdout.trim().equals("/sdcard/vshizuku-transfer"));

        FakeContainer noExternal = new FakeContainer(containerRoot, externalRoot);
        noExternal.externalSupported = false;
        VirtualShell noExternalShell = new VirtualShell(noExternal, allowAll, device);
        r = noExternalShell.execute("x", "external-root");
        check("external-root reports unavailable container support",
                r.exitCode != 0
                        && r.stderr.contains("external transfer root not available"));

        // ------------------------------------------------------------
        // Interactive VirtualShellProcess
        // ------------------------------------------------------------
        PipedInputStream interactiveIn = new PipedInputStream(1 << 16);
        PipedOutputStream interactiveOut = new PipedOutputStream(interactiveIn);
        Capture out = new Capture();
        Capture err = new Capture();
        VirtualShellProcess interactive = shell.startProcess("x", new String[]{"sh"},
                new String[]{"PROC_ENV=abc"}, "/data/local/tmp",
                interactiveIn, out, err);
        sendLine(interactiveOut, "cd a");
        sendLine(interactiveOut, "pwd");
        check("interactive shell streams pwd while alive",
                waitForText(out, "/data/local/tmp/a\n", 3000));
        check("interactive process alive before exit", interactive.alive());
        sendLine(interactiveOut, "export E=val");
        sendLine(interactiveOut, "echo $E $PROC_ENV");
        check("interactive shell preserves env and cwd",
                waitForText(out, "val abc\n", 3000));
        sendLine(interactiveOut, "false");
        sendLine(interactiveOut, "echo $?");
        check("interactive shell preserves $?",
                waitForText(out, "1\n", 3000));
        sendLine(interactiveOut, "exit 7");
        boolean interactiveDone = interactive.waitFor(3000, TimeUnit.MILLISECONDS);
        check("interactive shell exit N sets exit code",
                interactiveDone && interactive.exitValue() == 7
                        && !interactive.alive());
        check("interactive shell stderr empty", err.text().isEmpty());
        try {
            interactiveOut.close();
        } catch (IOException ignored) {
        }

        PipedInputStream pathShIn = new PipedInputStream(1 << 12);
        PipedOutputStream pathShOut = new PipedOutputStream(pathShIn);
        Capture pathOut = new Capture();
        VirtualShellProcess pathSh = shell.startProcess("x",
                new String[]{"/system/bin/sh"}, null, null, pathShIn, pathOut, new Capture());
        sendLine(pathShOut, "echo pathsh");
        check("interactive path shell streams output",
                waitForText(pathOut, "pathsh\n", 3000));
        sendLine(pathShOut, "exit 3");
        check("interactive path shell exit", pathSh.waitFor(3000, TimeUnit.MILLISECONDS)
                && pathSh.exitValue() == 3);
        try {
            pathShOut.close();
        } catch (IOException ignored) {
        }

        // ------------------------------------------------------------
        // Script process stdin streaming
        // ------------------------------------------------------------
        PipedInputStream catIn = new PipedInputStream(1 << 20);
        PipedOutputStream catWriter = new PipedOutputStream(catIn);
        Capture catOut = new Capture();
        Capture catErr = new Capture();
        VirtualShellProcess catProc = shell.startProcess("x",
                new String[]{"sh", "-c", "cat > /data/local/tmp/stdin-stream.bin"},
                new String[]{"HOME=/data/local/tmp"}, "/data/local/tmp",
                catIn, catOut, catErr);
        byte[] chunkA = new byte[150000];
        byte[] chunkB = new byte[200000];
        for (int i = 0; i < chunkA.length; i++) chunkA[i] = (byte) (i * 13 + 1);
        for (int i = 0; i < chunkB.length; i++) chunkB[i] = (byte) (i * 17 + 3);
        catWriter.write(chunkA);
        catWriter.flush();
        check("script cat process alive before stdin EOF", catProc.alive());
        catWriter.write(chunkB);
        catWriter.flush();
        catWriter.close();
        boolean catDone = catProc.waitFor(5000, TimeUnit.MILLISECONDS);
        ByteArrayOutputStream expectedStdin = new ByteArrayOutputStream();
        expectedStdin.write(chunkA);
        expectedStdin.write(chunkB);
        File stdinTarget = new File(containerRoot, "data/local/tmp/stdin-stream.bin");
        check("sh -c cat reads stdin until EOF and exits 0",
                catDone && catProc.exitValue() == 0
                        && stdinTarget.length() == expectedStdin.size()
                        && Arrays.equals(Files.readAllBytes(stdinTarget.toPath()),
                        expectedStdin.toByteArray()));
        check("script cat stdout/stderr empty",
                catOut.text().isEmpty() && catErr.text().isEmpty());

        PipedInputStream openIn = new PipedInputStream(1 << 12);
        PipedOutputStream keepOpen = new PipedOutputStream(openIn);
        Capture echoOut = new Capture();
        Capture echoErr = new Capture();
        VirtualShellProcess echoProc = shell.startProcess("x",
                new String[]{"sh", "-c", "echo hi"}, null, null,
                openIn, echoOut, echoErr);
        boolean echoDone = echoProc.waitFor(2000, TimeUnit.MILLISECONDS);
        check("commands that do not read stdin do not block on open stdin",
                echoDone && echoProc.exitValue() == 0
                        && echoOut.text().equals("hi\n") && echoErr.text().isEmpty());
        try {
            keepOpen.close();
        } catch (IOException ignored) {
        }

        Capture streamOut = new Capture();
        Capture streamErr = new Capture();
        VirtualShellProcess streamProc = shell.startProcess("x",
                new String[]{"sh", "-c", "echo first; sleep 0.4; echo second; exit 3"},
                null, null, null, streamOut, streamErr);
        boolean sawFirstWhileAlive = waitForText(streamOut, "first\n", 1500)
                && streamProc.alive();
        boolean streamDone = streamProc.waitFor(3000, TimeUnit.MILLISECONDS);
        check("sh -c streams output per segment and exits 3",
                sawFirstWhileAlive && streamDone && streamProc.exitValue() == 3
                        && streamOut.text().equals("first\nsecond\n")
                        && streamErr.text().isEmpty());

        final boolean[] stdoutClosed = {false};
        final boolean[] stdinClosed = {false};
        OutputStream trackingOut = new OutputStream() {
            @Override public void write(int b) {
            }
            @Override public void close() {
                stdoutClosed[0] = true;
            }
        };
        InputStream trackingIn = new ByteArrayInputStream(new byte[0]) {
            @Override public void close() {
                stdinClosed[0] = true;
            }
        };
        VirtualShellProcess closeProc = shell.startProcess("x",
                new String[]{"sh", "-c", "echo hi"}, null, null, trackingIn,
                trackingOut, new Capture());
        boolean closeDone = closeProc.waitFor(3000, TimeUnit.MILLISECONDS);
        check("process closes provided stdout/stderr/stdin streams on finish",
                closeDone && closeProc.exitValue() == 0
                        && stdoutClosed[0] && stdinClosed[0]);

        Capture pwdOut = new Capture();
        VirtualShellProcess defaultCwdProc = shell.startProcess("x",
                new String[]{"sh", "-c", "pwd"}, null, null, null, pwdOut, new Capture());
        check("process default cwd is /data/local/tmp",
                defaultCwdProc.waitFor(3000, TimeUnit.MILLISECONDS)
                        && defaultCwdProc.exitValue() == 0
                        && pwdOut.text().equals("/data/local/tmp\n"));

        // exit codes and waitFor overloads
        VirtualShellProcess falseProc = shell.startProcess("x",
                new String[]{"sh", "-c", "false"}, null, null, null, new Capture(),
                new Capture());
        check("sh -c false exits 1",
                falseProc.waitFor(3000, TimeUnit.MILLISECONDS)
                        && falseProc.exitValue() == 1);

        Capture unknownErr = new Capture();
        VirtualShellProcess unknownProc = shell.startProcess("x",
                new String[]{"sh", "-c", "frobnicate"}, null, null, null,
                new Capture(), unknownErr);
        check("sh -c unknown exits 127 with stderr",
                unknownProc.waitFor(3000, TimeUnit.MILLISECONDS)
                        && unknownProc.exitValue() == 127
                        && unknownErr.text().contains("Unsupported"));

        VirtualShellProcess argvFalse = shell.startProcess("x",
                new String[]{"false"}, null, null, null, new Capture(), new Capture());
        check("argv false exits 1",
                argvFalse.waitFor(3000, TimeUnit.MILLISECONDS)
                        && argvFalse.exitValue() == 1);

        VirtualShellProcess argvEcho = shell.startProcess("x",
                new String[]{"echo", "hello world"}, null, null, null,
                new Capture(), new Capture());
        check("argv echo runs once",
                argvEcho.waitFor(3000, TimeUnit.MILLISECONDS)
                        && argvEcho.exitValue() == 0);

        VirtualShellProcess exit5 = shell.startProcess("x",
                new String[]{"sh", "-c", "exit 5"}, null, null, null,
                new Capture(), new Capture());
        check("blocking waitFor returns exit code", exit5.waitFor() == 5);

        Capture envOut = new Capture();
        VirtualShellProcess scriptEnvProc = shell.startProcess("x",
                new String[]{"sh", "-c", "echo $PROC_VAR"}, new String[]{"PROC_VAR=scriptenv"},
                null, null, envOut, new Capture());
        check("sh -c sees process env",
                scriptEnvProc.waitFor(3000, TimeUnit.MILLISECONDS)
                        && scriptEnvProc.exitValue() == 0
                        && envOut.text().equals("scriptenv\n"));

        final VirtualShellProcess multi = shell.startProcess("x",
                new String[]{"sh", "-c", "sleep 0.1; echo ok"}, null, null, null,
                new Capture(), new Capture());
        final int[] waiterResults = {-1, -1};
        Thread waiterA = new Thread(new Runnable() {
            @Override public void run() {
                waiterResults[0] = multi.waitFor();
            }
        });
        Thread waiterB = new Thread(new Runnable() {
            @Override public void run() {
                waiterResults[1] = multi.waitFor();
            }
        });
        waiterA.start();
        waiterB.start();
        waiterA.join(3000);
        waiterB.join(3000);
        check("multiple waiters observe the same exit code",
                waiterResults[0] == 0 && waiterResults[1] == 0
                        && multi.exitValue() == 0);

        // long-running process: start async, timeout, destroy
        Capture sleepOut = new Capture();
        Capture sleepErr = new Capture();
        long startBegan = System.nanoTime();
        VirtualShellProcess sleeper = shell.startProcess("x",
                new String[]{"sh", "-c", "sleep 5"}, null, "/data/local/tmp",
                null, sleepOut, sleepErr);
        long startMs = (System.nanoTime() - startBegan) / 1000000L;
        check("startProcess returns immediately for long command", startMs < 1000);
        check("long command is alive", sleeper.alive());
        check("waitFor timeout returns false while sleeping",
                !sleeper.waitFor(150, TimeUnit.MILLISECONDS));
        long quickBegan = System.currentTimeMillis();
        ShellCommandHandler.ShellResult quickDuringSleep = shell.execute("x",
                "ls /data/local/tmp");
        check("other commands stay responsive while sleep process is alive",
                quickDuringSleep.exitCode == 0
                        && System.currentTimeMillis() - quickBegan < 1000);
        boolean exitValueThrew = false;
        try {
            sleeper.exitValue();
        } catch (IllegalThreadStateException e) {
            exitValueThrew = true;
        }
        check("exitValue throws while alive", exitValueThrew);
        long destroyBegan = System.nanoTime();
        sleeper.destroy();
        long destroyMs = (System.nanoTime() - destroyBegan) / 1000000L;
        check("destroy returns promptly", destroyMs < 1000);
        int immediateCode = -1;
        try {
            immediateCode = sleeper.exitValue();
        } catch (IllegalThreadStateException ignored) {
        }
        check("destroy marks exit value promptly as nonzero", immediateCode != 0);
        boolean stopped = sleeper.waitFor(3000, TimeUnit.MILLISECONDS);
        int stopCode = stopped ? sleeper.exitValue() : -999;
        check("destroyed sleep waitFor returns nonzero promptly",
                stopped && stopCode != 0);
        check("destroyed process is not alive", !sleeper.alive());

        // destroy blocked stdin reader
        PipedInputStream blockedIn = new PipedInputStream(1 << 12);
        PipedOutputStream blockedWriter = new PipedOutputStream(blockedIn);
        Capture blockedErr = new Capture();
        VirtualShellProcess blocked = shell.startProcess("x",
                new String[]{"sh", "-c", "cat > /data/local/tmp/blocked.bin"},
                null, "/data/local/tmp", blockedIn, new Capture(), blockedErr);
        Thread.sleep(100);
        boolean blockedAlive = blocked.alive();
        long blockedDestroyBegan = System.nanoTime();
        blocked.destroy();
        long blockedDestroyMs = (System.nanoTime() - blockedDestroyBegan) / 1000000L;
        boolean blockedStopped = blocked.waitFor(3000, TimeUnit.MILLISECONDS);
        check("destroy unblocks a process waiting on stdin",
                blockedAlive && blockedDestroyMs < 1000 && blockedStopped
                        && blocked.exitValue() != 0);
        try {
            blockedWriter.close();
        } catch (IOException ignored) {
        }

        // ------------------------------------------------------------
        // Cleanup and summary
        // ------------------------------------------------------------
        deleteRecursive(containerRoot);
        deleteRecursive(externalRoot);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    static final class Capture extends OutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        @Override public synchronized void write(int b) {
            buffer.write(b);
        }

        @Override public synchronized void write(byte[] b, int off, int len) {
            buffer.write(b, off, len);
        }

        synchronized String text() {
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static boolean waitForText(Capture capture, String expected, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (capture.text().contains(expected)) return true;
            Thread.sleep(10);
        }
        return capture.text().contains(expected);
    }

    static void sendLine(PipedOutputStream out, String line) throws IOException {
        out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    static String readFile(File file) throws IOException {
        if (!file.isFile()) return "";
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    static void writeFile(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        writeBytes(file, text.getBytes(StandardCharsets.UTF_8));
    }

    static void writeBytes(File file, byte[] data) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(data);
        } finally {
            out.close();
        }
    }

    static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File c : children) deleteRecursive(c);
        }
        file.delete();
    }

    static final class RecordingPolicy implements PolicyEngine {
        final boolean denyFile;
        final boolean denyShell;
        final List<String> audits = Collections.synchronizedList(new ArrayList<String>());

        RecordingPolicy(boolean denyFile, boolean denyShell) {
            this.denyFile = denyFile;
            this.denyShell = denyShell;
        }

        @Override public Decision check(String pkg, Capability capability, String detail) {
            if (denyFile && capability == Capability.FILE_ACCESS) return Decision.DENY;
            if (denyShell && capability == Capability.SHELL_COMMANDS) return Decision.DENY;
            return Decision.ALLOW;
        }

        @Override public void audit(String pkg, Capability capability, String detail,
                                    Decision decision) {
            audits.add(capability.name() + ":" + decision + ":" + detail);
        }

        boolean saw(Capability capability) {
            synchronized (audits) {
                for (String entry : audits) {
                    if (entry.startsWith(capability.name() + ":")) return true;
                }
            }
            return false;
        }
    }

    static final class FakeContainer implements VirtualContainer {
        final File containerRoot;
        final File externalRoot;
        boolean externalSupported = true;

        FakeContainer(File containerRoot, File externalRoot) {
            this.containerRoot = containerRoot;
            this.externalRoot = externalRoot;
        }

        @Override public List<String> listVirtualPackages(String pkg) {
            return Arrays.asList("com.example.a");
        }

        @Override public boolean installPackage(String pkg, String apkPath) { return false; }
        @Override public boolean setPackageFrozen(String pkg, String target, boolean frozen) {
            return false;
        }
        @Override public boolean forceStop(String pkg, String target) { return false; }
        @Override public boolean startActivity(String pkg, String target, String activity) {
            return false;
        }
        @Override public String topPackage() { return "com.example.a"; }

        @Override public String resolveShellPath(String pkg, String shellPath) {
            if (shellPath == null) return null;
            String path = shellPath.startsWith("/") ? shellPath : "/" + shellPath;
            return new File(containerRoot, path.substring(1)).getAbsolutePath();
        }

        @Override public String displayShellPath(String pkg, String containerPath) {
            if (containerPath == null) return null;
            String root = containerRoot.getAbsolutePath();
            if (containerPath.equals(root)) return "/";
            if (containerPath.startsWith(root + "/")) {
                return containerPath.substring(root.length());
            }
            return containerPath;
        }

        @Override public boolean isFileCommandAllowed(String pkg, String containerPath) {
            if (containerPath == null) return false;
            String root = containerRoot.getAbsolutePath();
            return containerPath.equals(root) || containerPath.startsWith(root + "/");
        }

        @Override public String resolveExternalPath(String pkg, String path) {
            if (!externalSupported || path == null || path.isEmpty()) return null;
            try {
                File target;
                if (".".equals(path)) {
                    target = externalRoot;
                } else if (path.startsWith("external:")) {
                    target = new File(externalRoot, path.substring("external:".length()));
                } else if (path.equals("/sdcard/vshizuku-transfer")) {
                    target = externalRoot;
                } else if (path.startsWith("/sdcard/vshizuku-transfer/")) {
                    target = new File(externalRoot,
                            path.substring("/sdcard/vshizuku-transfer/".length()));
                } else if (path.startsWith("/")) {
                    return null;
                } else {
                    target = new File(externalRoot, path);
                }
                String root = externalRoot.getCanonicalPath();
                String canonical = target.getCanonicalPath();
                if (!canonical.equals(root) && !canonical.startsWith(root + File.separator)) {
                    return null;
                }
                return canonical;
            } catch (IOException e) {
                return null;
            }
        }

        @Override public String displayExternalPath(String pkg, String containerPath) {
            if (!externalSupported || containerPath == null) return containerPath;
            try {
                String root = externalRoot.getCanonicalPath();
                String canonical = new File(containerPath).getCanonicalPath();
                if (canonical.equals(root)) return "/sdcard/vshizuku-transfer";
                if (canonical.startsWith(root + File.separator)) {
                    return "/sdcard/vshizuku-transfer/"
                            + canonical.substring(root.length() + 1);
                }
            } catch (IOException ignored) {
            }
            return containerPath;
        }
    }
}

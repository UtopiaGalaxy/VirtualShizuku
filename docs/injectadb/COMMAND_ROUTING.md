# Virtual Shell command routing

The virtual shell no longer uses one large `switch (cmd)` with per-option
branches. Shell syntax stays in the real `/system/bin/sh`; argv from every
external command is delivered to the `:vshizuku` service, parsed, and routed.

## Layers

1. **Execution hook** (`Bcore/.../Hook/ProcessExecHook.cpp`)
   - rewrites `java.lang.UNIXProcess.forkAndExec` before fork;
   - maps `/data/local/tmp`, `/sdcard`, and the caller app's data dir;
   - prepends the shim directory to `PATH` and keeps argv/stdin/cwd/env exact;
   - rewrites hardcoded `/system/bin/<cmd>` and `/system/xbin/<cmd>` to the
     corresponding shim when one exists.

2. **Shim transport** (`tools/vshizuku-shim/shim.c`, `app/.../ShimMain.java`,
   `app/.../VirtualShizukuProcessService.java`)
   - binary framed requests: package, cwd, argv, stdin;
   - responses carry raw stdout/stderr and exit code;
   - the ARM native helper handles the common path; app_process remains the
     fallback and streaming-logcat helper.

3. **Command registry** (`virtualshizuku/.../CommandRouter.java`)
   - `VirtualCommand` implementations register by name and alias;
   - `OptionParser` handles `-x`, `-xyz`, `--flag`, `--flag=value`, `-x value`,
     `--`, and options before or after positionals;
   - capability is derived per handler (and per subcommand where applicable)
     before the policy check.
   - `CommandSchema` + `SchemaCommand` describe the command -> subcommand tree
     -> option schema -> handler path. Options declared on the root apply to
     every descendant; a subcommand option applies only to that node and its
     children. Unknown options and unknown subcommands are rejected before
     the handler runs.

4. **Shared virtual state** (`VirtualDeviceState.java`)
   - properties, settings, device_config, display size/density, battery,
     lockscreen, connectivity toggles and features live in one object;
   - settings are per-user: user 0 keeps the legacy `namespace/key` layout,
     other users use `@user/namespace/key`; `settings --user` and
     `ParsedArgs.userId()` expose the isolation;
   - `VirtualShell` reloads a file snapshot at command start and persists each
     mutation under a file lock when constructed with
     `blackbox/system/vshizuku-device-state.properties`, so the `:vshizuku`
     UserService process and every virtual app process share settings,
     overrides and properties across processes without holding the lock
     across blocking commands;
   - command handlers only mutate this state or call shared virtual services.

5. **Shared virtual services** (`service/VirtualSystemServices.java`)
   - `VirtualPackageService`, `VirtualActivityService`,
     `VirtualSettingsService`, `VirtualAppOpsService`,
     `VirtualDisplayService`, `VirtualPowerService`, `VirtualDeviceService`
     and `VirtualFileService` are created once per shell and shared by all
     command handlers;
   - `VirtualFileCommands` resolves paths only through `VirtualFileService`,
     which enforces the container resolver and file-access policy;
   - `DumpWriter` centralizes dumpsys line/heading/property formatting.
   - future `RemoteTransactRouter` handlers should use the same instances
     rather than talking to `VirtualContainer` directly.

## Current command handlers

`pm`, `am`, `settings`, `appops`, `dumpsys`, `content`, `device_config`,
`locksettings`, `ime`, `logcat`, `dpm`, `input`, `screencap`, `uiautomator`,
`cmd`, and the system aliases (`id`, `whoami`, `pwd`, `echo`, `wm`,
`getprop`, `setprop`, `service`, `svc`).

`cmd` reuses the same handlers for `package`, `activity`, `appops`, and
`input`, and shares virtual namespaces for `window`, `user`, `connectivity`,
`notification`, `power` and `bluetooth_manager`. `wm` supports size/density
overrides and reset; `svc` toggles virtual wifi/data/bluetooth/nfc state; `pm`
supports `list features`/`has-feature`. Adding a handler to `CommandRouter`
automatically exposes both its top-level command and its PATH shim (the
dedicated process builds the shim list from
`VirtualShell.supportedCommands()`, with file utilities and the explicit
`screenrecord` rejection kept as legacy shims).

The schema-routed families currently are: `pm`, `am`, `settings`, `appops`,
`content`, `device_config`, `locksettings`, `ime`, `logcat`, `dpm`,
`screencap`, `uiautomator`, `dumpsys`, `input`, `clipboard`, the file
transfer commands (`push`, `pull`, `sync`, `external-root`), the system
commands (`id`, `whoami`, `pwd`, `echo`, `wm`, `getprop`, `setprop`,
`service`, `svc`), and the virtual Android service namespaces (`window`,
`display`, `user`, `connectivity`, `notification`, `power`,
`bluetooth_manager`). `wm rotation` reports the persisted rotation lock state
shared with `IWindowManager` Binder calls; `clipboard get|set|clear` shares
the per-package clipboard with `IClipboard`.

`input`, `screencap` and `uiautomator dump` additionally accept
`--target <package>` to address a live virtual app debug agent by package
rather than the most recently resumed one; see `CROSS_APP_AUTOMATION.md`.

`cmd` stays a dynamic service dispatcher because its service namespace is
runtime-selectable; it is registered through `CommandSchema` with root
pass-through, then each selected service reuses the schema-routed handler
above so the child validates its own options. File utilities in
`VirtualFileCommands` are now registered
through `CommandSchema` as well; their legacy body still handles the actual
argument semantics (GNU-style `-name`, `-n/-c`, `test -eq` operators), while
the schema declares the accepted option surface and resolves paths through
`VirtualFileService`.

## Adding coverage

- Prefer a `SchemaCommand`: declare subcommand nodes and their value/flag
  options on `CommandSchema.Builder`, then register the handler. Only fall
  back to a raw `VirtualCommand` for genuinely dynamic command names such as
  `cmd <service>`.
- Add a service method or container contract when the operation needs host
  state; container operations that are not implemented still return an
  explicit error instead of faking success.
- Shared virtual services should be reused by both CLI handlers and future
  `RemoteTransactRouter` Parcel codecs so Binder wrappers and shell commands
  see the same state.

File utilities receive stdin/cwd and support the common GNU/Android options
used by agent probes (`grep -m/-E/-o/-c`, `head -c`, `wc` on stdin).

## Shell interpreter and interactive processes (4.1.0)

`VirtualShell.execute` and `newProcess` use the pure-Java
`ShellInterpreter` instead of only argv splitting:

- quoting/escapes, `#` comments, `$VAR`/`${VAR}`/`$?` expansion;
- shell variables and exports (`VAR=value cmd`, `export`, `unset`, `env`),
  default environment (`PATH`, `HOME`, `TMPDIR`, `USER`, `SHELL`);
- `cd`/`pwd` with lexical path normalisation and container access checks;
- `;`, newline, `&&`, `||`, pipelines `|` (last-stage exit status);
- `<`, `>`, `>>`, `2>`, `2>>`, `2>&1`, `&>`/`&>>` redirections with policy
  checks on file writes;
- exit codes 127 for unknown commands, and explicit errors for unsupported
  background `&`.

`VirtualShellProcess` runs the interpreter on a worker thread and closes its
stdout/stderr streams on exit. `newProcess` returns an `IRemoteProcess` backed
by three pipes: client stdin writes close to give the child EOF, stdout/stderr
are drained continuously, and `waitFor`/`waitForTimeout`/`exitValue`/`alive`/
`destroy` operate on the live process. `sh -c` runs a script; `sh` runs an
interactive line shell preserving cwd/environment/`$?`; other argv runs once.

## Chunked file transfer (4.1.0)

`VirtualFileTransfer` caps each chunk at 256 KiB. `IShizukuService` extension
transactions 200-208 expose external root, push start/write/finish/abort, pull
start/read/finish and recursive sync-list. The external transfer root is the
host app's external files dir plus `/vshizuku-transfer`; it is addressable as
`/sdcard/vshizuku-transfer/...`, `external:...`, a relative path, or the real
root path. Shell commands:

```bash
push [-r] <externalPath> <containerPath>
pull [-r] <containerPath> <externalPath>
sync [--pull] <pathA> <pathB>
external-root
```

Push commits through a temporary file so failures never leave a partial
target; oversized chunks and missing/out-of-root paths return explicit errors.

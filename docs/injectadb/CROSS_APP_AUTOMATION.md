# Cross-app background automation

This document covers the host-side behavior needed when an automation app
switches between several virtual apps while the UI is not always on the same
app.

## Background persistence

- The Bcore daemon (`DaemonService`) is enabled by default in
  `BlackBoxLoader.kt`; existing installs that explicitly turned the setting
  off keep their stored choice.
- `:vshizuku` is started as a foreground service by the host main process and
  returns `START_STICKY`. A reboot/package-update receiver starts it again.
- The host app still needs the usual device-level exemptions on aggressive
  OEM ROMs (battery optimization / autostart). Android can always reclaim a
  process, so the foreground notification is the visible guarantee that the
  service is running.
- Individual virtual app processes (`:pN`) are still ordinary cached
  processes; this change does not pin every virtual app in the background.
  Use `am start` to bring a target app up before a long UI flow.

## Choosing a target app

Every virtual app process writes a record to
`vshizuku-debug/agents/<pid>.agent`:

```
<package> <pid> <abstract-socket-name> <active-0|1> <updatedAtMillis>
```

The bridge selects the most recently updated active record when no target is
specified, and otherwise the most recently updated record of the requested
package. A failed abstract-socket connect removes that record and tries the
next candidate.

The debug commands accept an explicit target:

```
input --target com.example.target tap 540 1200
input tap 540 1200 --target com.example.target
screencap --target com.example.target /sdcard/Downloads/shot.png
uiautomator dump --target com.example.target /sdcard/Downloads/ui.xml
```

`input`, `screencap` and `uiautomator dump` are still permission-gated by the
requesting package's VirtualShizuku grant. Without `--target` the commands
keep the previous foreground-selection behavior.

For reliable UI interaction the target app should have a live debug agent and
be in a state where its view hierarchy is attached; bringing it to the
foreground with `am start` before reading the UI tree or injecting coordinates
is the safest cross-app sequence. View-level injection is local to the
target's virtual process and does not use host input permissions.

`am start -W` (and `--wait`) waits for the target's fresh debug-agent
registration before returning, including after `-S`/`--stop`; it prints
`Status: ok` like the platform tool. String extras such as
`--es mode text` are forwarded to the launched virtual Activity, so
automation scripts can select the target's initial mode without relying on
defaults.

When the previous top ActivityRecord belongs to a process that has just been
force-stopped, Bcore now falls back to a new-task launch instead of routing
the proxy Activity through the dead process's appThread. This prevents a
random no-Activity target after fast stop/start cycles; `-S` also lets the
old process settle briefly before relaunching.

`ActivityStack` additionally prunes task records whose ProcessRecord is no
longer registered/alive before resolving a launch, so the next launch uses a
live task top (for example the automation app) instead of a stale target
record left behind by force-stop.

`am start -S -W` also handles the focus transition explicitly:

- Debug-agent records whose PID no longer exists are ignored and removed, so
  a killed app's `active=true` record cannot be reported as foreground.
- For a force-stop while the target is foreground, the command waits for
  focus to return to another freshly resumed virtual app before starting the
  proxy. Starting while Android is still tearing down the old host activity
  can drop the launch and leave the target process without an Activity.
- `-W` accepts only a live, resumed target entry written at/after the launch,
  read together with its package and PID as one snapshot. If the target does
  not come to the foreground within the timeout, the command prints
  `Status: timeout`, exits non-zero, and writes an error to stderr instead of
  reporting a false `Status: ok`.

# Integration contract with PixelBlackBox

This repository does not modify PixelBlackBox. Integration is done in a
separate fork/build that depends on InjectADB as a module and implements
the contracts in `injectadb-api`. What the container must provide:

1. **Injection point** — load the InjectADB client into every virtual
   process during startup (e.g. around `BActivityThread.handleBindApplication`),
   before app code runs.
2. **Virtual package service** — list/install/uninstall/freeze/force-stop
   virtual apps, resolve intents, package visibility filtered by policy.
3. **Virtual activity service** — start/stop activities and services,
   broadcast routing, real-time top activity (package, process, activity).
4. **IO redirection** — mapping of shell-visible paths into container
   storage, consistent with the privacy branch's storage scopes.
5. **Policy + audit** — per-virtual-app capability grants, audit log sink,
   screenshot/UI-tree redaction hook, high-risk action confirmation.
6. **Process routing** — a hub in the container's main service process that
   can deliver bus events to any virtual process and return results
   (including large payloads via shared memory or files, not Binder).

Open questions for the audit: exact class/method names for the above in
PixelBlackBox, Android version range, whether the privacy branch's proxies
are already the single interception layer, and the test device/ROM.

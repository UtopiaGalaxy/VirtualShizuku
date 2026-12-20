#!/usr/bin/env bash
# Pure-Java core tests. Needs JDK 17+. No Android SDK, no Gradle.
set -euo pipefail
cd "$(dirname "$0")"
OUT="$(mktemp -d)"
javac -d "$OUT" $(find injectadb-api/src/main/java virtualshizuku/src/main/java virtualshizuku/src/test/java -name '*.java')
java -cp "$OUT" dev.injectadb.virtualshizuku.VirtualShellTest && java -cp "$OUT" dev.injectadb.virtualshizuku.Steps5To8Test && java -cp "$OUT" dev.injectadb.virtualshizuku.DebugCommandsTest && java -cp "$OUT" dev.injectadb.virtualshizuku.DebugAgentRegistryTest && java -cp "$OUT" dev.injectadb.virtualshizuku.PackageInstallTest && java -cp "$OUT" dev.injectadb.virtualshizuku.ShellPhase24Test && java -cp "$OUT" dev.injectadb.virtualshizuku.BinderOpsTest

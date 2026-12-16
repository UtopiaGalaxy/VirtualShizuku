#include "ProcessExecHook.h"

#include <cstdint>

#include "JniHook/JniHook.h"
#include "Log.h"

#include <ctype.h>
#include <cstdlib>
#include <cstring>
#include <string>
#include <utility>
#include <vector>
#include <unistd.h>

// Child processes started by a Shizuku UserService must speak the
// VirtualShizuku shell, not the host shell. A UserService may pass its own
// PATH (the agent probe does exactly that) and write to virtual paths through
// shell redirection, so PATH shims alone are not enough. This hook rewrites
// java.lang.UNIXProcess.forkAndExec before the fork:
//   * prepends the shim directory to PATH and carries the package identity,
//   * rewrites /data/local/tmp, /sdcard and the caller app's data dir to the
//     container's real directories, including inside `sh -c` scripts and
//     the child working directory,
//   * keeps every other exec transparent.

namespace {

bool gInstalled = false;

bool readBytes(JNIEnv *env, jbyteArray arr, std::string &out) {
    out.clear();
    if (arr == nullptr) return true;
    jsize len = env->GetArrayLength(arr);
    if (len < 0) return false;
    if (len == 0) return true;
    out.resize(static_cast<size_t>(len));
    env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte *>(&out[0]));
    return !env->ExceptionCheck();
}

std::string cstr(const std::string &raw) {
    size_t z = raw.find('\0');
    return z == std::string::npos ? raw : raw.substr(0, z);
}

std::vector<std::string> splitNul(const std::string &raw, int count) {
    std::vector<std::string> out;
    if (count <= 0) return out;
    out.reserve(static_cast<size_t>(count));
    size_t pos = 0;
    for (int i = 0; i < count; ++i) {
        if (pos >= raw.size()) {
            out.emplace_back();
            continue;
        }
        size_t z = raw.find('\0', pos);
        if (z == std::string::npos) z = raw.size();
        out.push_back(raw.substr(pos, z - pos));
        pos = z + 1;
    }
    return out;
}

std::string joinNul(const std::vector<std::string> &items) {
    std::string out;
    for (const auto &item : items) {
        out += item;
        out.push_back('\0');
    }
    return out;
}

jbyteArray toByteArray(JNIEnv *env, const std::string &value) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(value.size()));
    if (arr != nullptr && !value.empty()) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(value.size()),
                                reinterpret_cast<const jbyte *>(value.data()));
    }
    return arr;
}

bool isBoundary(unsigned char c) {
    return !(isalnum(c) || c == '_' || c == '.' || c == '-');
}

std::string mapPaths(const std::string &input,
                     const std::vector<std::pair<std::string, std::string>> &maps) {
    if (input.empty() || maps.empty()) return input;
    std::string out;
    out.reserve(input.size() + 64);
    size_t i = 0;
    while (i < input.size()) {
        bool matched = false;
        if (i == 0 || isBoundary(static_cast<unsigned char>(input[i - 1]))) {
            for (const auto &m : maps) {
                if (m.first.empty()) continue;
                size_t n = m.first.size();
                if (i + n > input.size()) continue;
                if (input.compare(i, n, m.first) != 0) continue;
                size_t end = i + n;
                if (end == input.size()
                        || isBoundary(static_cast<unsigned char>(input[end]))) {
                    out += m.second;
                    i = end;
                    matched = true;
                    break;
                }
            }
        }
        if (!matched) {
            out.push_back(input[i]);
            ++i;
        }
    }
    return out;
}

std::string envValue(const char *name) {
    const char *v = getenv(name);
    return v != nullptr ? std::string(v) : std::string();
}

std::string basenameOf(const std::string &path) {
    size_t slash = path.find_last_of('/');
    return slash == std::string::npos ? path : path.substr(slash + 1);
}

bool startsWith(const std::string &value, const char *prefix) {
    size_t n = strlen(prefix);
    return value.size() >= n && value.compare(0, n, prefix) == 0;
}

bool shimExists(const std::string &shimDir, const std::string &name) {
    if (shimDir.empty() || name.empty()) return false;
    if (name.find('/') != std::string::npos) return false;
    std::string path = shimDir + "/" + name;
    return access(path.c_str(), X_OK) == 0;
}

// Hardcoded "/system/bin/pm" or "/system/xbin/settings" bypasses PATH.
// Rewrite those tokens to the shim directory for shell scripts, matching a
// real shell shim environment while keeping the underlying argv exact.
void rewriteAbsoluteCommands(std::string &text, const std::string &shimDir) {
    if (text.empty() || shimDir.empty()) return;
    static const char *roots[] = {"/system/bin/", "/system/xbin/"};
    for (const char *root : roots) {
        size_t pos = 0;
        size_t rootLen = strlen(root);
        while ((pos = text.find(root, pos)) != std::string::npos) {
            size_t nameStart = pos + rootLen;
            size_t end = nameStart;
            while (end < text.size()) {
                unsigned char c = static_cast<unsigned char>(text[end]);
                if (!(isalnum(c) || c == '_' || c == '-' || c == '.')) break;
                ++end;
            }
            if (end == nameStart) {
                pos = nameStart;
                continue;
            }
            std::string name = text.substr(nameStart, end - nameStart);
            if (shimExists(shimDir, name)) {
                std::string replacement = shimDir + "/" + name;
                text.replace(pos, end - pos, replacement);
                pos += replacement.size();
            } else {
                pos = end;
            }
        }
    }
}

std::vector<std::pair<std::string, std::string>> buildMappings() {
    std::vector<std::pair<std::string, std::string>> maps;
    std::string tmp = envValue("VSHIZUKU_TMP_DIR");
    if (!tmp.empty()) maps.emplace_back("/data/local/tmp", tmp);
    std::string sdcard = envValue("VSHIZUKU_SDCARD_DIR");
    if (!sdcard.empty()) {
        maps.emplace_back("/storage/emulated/0", sdcard);
        maps.emplace_back("/sdcard", sdcard);
        maps.emplace_back("/mnt/sdcard", sdcard);
        maps.emplace_back("/storage/self/primary", sdcard);
    }
    std::string vroot = envValue("VSHIZUKU_VROOT");
    std::string pkg = envValue("VSHIZUKU_PACKAGE");
    if (!vroot.empty() && !pkg.empty()) {
        std::string target = vroot + "/data/user/0/" + pkg;
        maps.emplace_back("/data/data/" + pkg, target);
        maps.emplace_back("/data/user/0/" + pkg, target);
    }
    return maps;
}

bool hasEnvKey(const std::vector<std::string> &envs, const std::string &key) {
    size_t n = key.size();
    for (const auto &e : envs) {
        if (e.size() > n && e.compare(0, n, key) == 0 && e[n] == '=') return true;
    }
    return false;
}

void addEnvIfMissing(std::vector<std::string> &envs, const char *key) {
    if (key == nullptr) return;
    std::string k(key);
    if (hasEnvKey(envs, k)) return;
    const char *v = getenv(key);
    if (v == nullptr || v[0] == '\0') return;
    envs.push_back(k + "=" + v);
}

bool rewriteSimpleShell(const std::vector<std::string> &shellArgs,
                        const std::string &shimDir,
                        std::string &outProg,
                        std::vector<std::string> &outArgs) {
    if (shimDir.empty() || shellArgs.size() != 2 || shellArgs[0] != "-c") {
        return false;
    }
    const std::string &script = shellArgs[1];
    if (script.empty()) return false;
    std::vector<std::string> tokens;
    std::string current;
    static const char *bad = "\"'\\$`;|&<>(){}[]*?~#=\n\r\t!";
    for (size_t i = 0; i < script.size(); ++i) {
        char c = script[i];
        if (c == ' ' || c == '\t') {
            if (!current.empty()) {
                tokens.push_back(current);
                current.clear();
            }
            continue;
        }
        if (strchr(bad, c) != nullptr) return false;
        current.push_back(c);
    }
    if (!current.empty()) tokens.push_back(current);
    if (tokens.empty() || tokens.size() > 64) return false;
    const std::string &head = tokens[0];
    if (head.empty() || head[0] == '-' || head[0] == '.'
            || head.find('/') != std::string::npos) {
        return false;
    }
    for (size_t i = 0; i < head.size(); ++i) {
        unsigned char c = static_cast<unsigned char>(head[i]);
        if (!(isalnum(c) || c == '_' || c == '-' || c == '.')) return false;
    }
    std::string path = shimDir + "/" + head;
    if (access(path.c_str(), X_OK) != 0) return false;
    outProg = path;
    outArgs.assign(tokens.begin() + 1, tokens.end());
    return true;
}

} // namespace

HOOK_JNI(jint, forkAndExec, JNIEnv *env, jobject obj,
         jbyteArray prog, jbyteArray argBlock, jint argc,
         jbyteArray envBlock, jint envc, jbyteArray dir,
         jintArray fds, jboolean redirectErrorStream) {
    std::string progRaw, argRaw, envRaw, dirRaw;
    bool progOk = readBytes(env, prog, progRaw);
    bool argOk = readBytes(env, argBlock, argRaw);
    bool envOk = readBytes(env, envBlock, envRaw);
    bool dirOk = readBytes(env, dir, dirRaw);
    if (!progOk || !argOk || !envOk || !dirOk) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return orig_forkAndExec(env, obj, prog, argBlock, argc,
                                envBlock, envc, dir, fds, redirectErrorStream);
    }

    auto maps = buildMappings();
    std::string progStr = cstr(progRaw);
    std::vector<std::string> args = splitNul(argRaw, argc);
    std::string shimDir = envValue("VSHIZUKU_SHIM_DIR");
    std::string progBase = basenameOf(progStr);
    bool isShell = (progBase == "sh" || progBase == "mksh" || progBase == "bash");
    if (isShell) {
        bool foundC = false;
        for (size_t i = 0; i < args.size(); ++i) {
            if (args[i] == "-c" && i + 1 < args.size()) {
                args[i + 1] = mapPaths(args[i + 1], maps);
                rewriteAbsoluteCommands(args[i + 1], shimDir);
                for (size_t j = i + 2; j < args.size(); ++j) {
                    args[j] = mapPaths(args[j], maps);
                }
                foundC = true;
                break;
            }
        }
        if (!foundC) {
            for (auto &arg : args) arg = mapPaths(arg, maps);
        }
    } else {
        for (auto &arg : args) arg = mapPaths(arg, maps);
    }
    progStr = mapPaths(progStr, maps);
    if (!isShell && shimExists(shimDir, basenameOf(progStr))
            && (startsWith(progStr, "/system/bin/")
                    || startsWith(progStr, "/system/xbin/"))) {
        progStr = shimDir + "/" + basenameOf(progStr);
    }
    jint outArgc = argc;
    if (isShell) {
        std::string fastProg;
        std::vector<std::string> fastArgs;
        if (rewriteSimpleShell(args, shimDir, fastProg, fastArgs)) {
            progStr = fastProg;
            args.swap(fastArgs);
            outArgc = static_cast<jint>(args.size());
        }
    }

    std::vector<std::string> envs = splitNul(envRaw, envc);
    bool hasPath = false;
    for (auto &entry : envs) {
        size_t eq = entry.find('=');
        if (eq == std::string::npos) continue;
        std::string key = entry.substr(0, eq);
        std::string value = entry.substr(eq + 1);
        value = mapPaths(value, maps);
        if (key == "PATH") {
            hasPath = true;
            if (!shimDir.empty()
                    && value.compare(0, shimDir.size(), shimDir) != 0) {
                value = value.empty() ? shimDir : (shimDir + ":" + value);
            }
        }
        entry = key + "=" + value;
    }
    if (!hasPath && !shimDir.empty()) {
        std::string originalPath = envValue("PATH");
        envs.push_back("PATH=" + shimDir
                + (originalPath.empty() ? "" : (":" + originalPath)));
    }
    addEnvIfMissing(envs, "VSHIZUKU_PACKAGE");
    addEnvIfMissing(envs, "VSHIZUKU_LOG_DIR");
    addEnvIfMissing(envs, "VSHIZUKU_SHIM_DIR");
    addEnvIfMissing(envs, "VSHIZUKU_VROOT");
    addEnvIfMissing(envs, "VSHIZUKU_TMP_DIR");
    addEnvIfMissing(envs, "VSHIZUKU_SDCARD_DIR");
    addEnvIfMissing(envs, "VSHIZUKU_APK");

    std::string newDirStr = mapPaths(cstr(dirRaw), maps);

    // forkAndExec expects prog/dir as NUL-terminated C strings, exactly like
    // ProcessImpl.toCString() produced them. Do not drop the terminator.
    std::string progC = progStr;
    progC.push_back('\0');
    std::string dirC = newDirStr;
    dirC.push_back('\0');
    jbyteArray newProg = toByteArray(env, progC);
    jbyteArray newArgBlock = toByteArray(env, joinNul(args));
    jbyteArray newEnvBlock = toByteArray(env, joinNul(envs));
    jbyteArray newDir = dir == nullptr ? nullptr : toByteArray(env, dirC);
    if (env->ExceptionCheck() || newProg == nullptr || newArgBlock == nullptr
            || newEnvBlock == nullptr || (dir != nullptr && newDir == nullptr)) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (newProg != nullptr) env->DeleteLocalRef(newProg);
        if (newArgBlock != nullptr) env->DeleteLocalRef(newArgBlock);
        if (newEnvBlock != nullptr) env->DeleteLocalRef(newEnvBlock);
        if (newDir != nullptr) env->DeleteLocalRef(newDir);
        return orig_forkAndExec(env, obj, prog, argBlock, argc,
                                envBlock, envc, dir, fds, redirectErrorStream);
    }

    jint result = orig_forkAndExec(env, obj, newProg, newArgBlock, outArgc,
                                   newEnvBlock, static_cast<jint>(envs.size()),
                                   newDir, fds, redirectErrorStream);
    jthrowable pending = env->ExceptionOccurred();
    if (pending != nullptr) env->ExceptionClear();
    env->DeleteLocalRef(newProg);
    env->DeleteLocalRef(newArgBlock);
    env->DeleteLocalRef(newEnvBlock);
    if (newDir != nullptr) env->DeleteLocalRef(newDir);
    if (pending != nullptr) env->Throw(pending);
    return result;
}

void ProcessExecHook::init(JNIEnv *env) {
    if (gInstalled) return;
    try {
        JniHook::HookJniFun(env, "java/lang/UNIXProcess", "forkAndExec",
                            "([B[BI[BI[B[IZ)I",
                            (void *) new_forkAndExec,
                            (void **) (&orig_forkAndExec), false);
        if (orig_forkAndExec != nullptr) {
            gInstalled = true;
            ALOGD("ProcessExecHook: UNIXProcess.forkAndExec hooked");
        } else {
            ALOGE("ProcessExecHook: UNIXProcess.forkAndExec hook failed");
        }
    } catch (...) {
        ALOGE("ProcessExecHook: exception while installing hook");
    }
}

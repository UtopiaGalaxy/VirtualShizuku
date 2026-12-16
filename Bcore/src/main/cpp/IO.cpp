



#include "IO.h"
#include "Log.h"

jmethodID getAbsolutePathMethodId;

list<IO::RelocateInfo> relocate_rule;

char *replace(const char *str, const char *src, const char *dst) {
    const char *pos = str;
    int count = 0;
    while ((pos = strstr(pos, src))) {
        count++;
        pos += strlen(src);
    }

    size_t result_len = strlen(str) + (strlen(dst) - strlen(src)) * count + 1;
    char *result = (char *) malloc(result_len);
    memset(result, 0, strlen(result));

    const char *left = str;
    const char *right = nullptr;

    while ((right = strstr(left, src))) {
        strncat(result, left, right - left);
        strcat(result, dst);
        right += strlen(src);
        left = right;
    }
    strcat(result, left);
    return result;
}

const char *IO::redirectPath(const char *__path) {
    
    if (strstr(__path, "resource-cache")) {
        ALOGD("Blocking resource-cache path: %s", __path);
        return strdup("/dev/null");
    }
    
    
    if (strstr(__path, "@idmap")) {
        ALOGD("Blocking idmap path: %s", __path);
        return strdup("/dev/null");
    }
    
    
    if (strstr(__path, "systemui") && (strstr(__path, ".frro") || strstr(__path, "-accent-") || strstr(__path, "-dynamic-") || strstr(__path, "-neutral-"))) {
        ALOGD("Blocking systemui problematic path: %s", __path);
        return strdup("/dev/null");
    }
    
    
    if (strstr(__path, "data@resource-cache@")) {
        ALOGD("Blocking data@resource-cache@ pattern: %s", __path);
        return strdup("/dev/null");
    }
    
    
    if (strstr(__path, ".frro")) {
        ALOGD("Blocking .frro file: %s", __path);
        return strdup("/dev/null");
    }
    
    
    if (strstr(__path, "systemui")) {
        ALOGD("Blocking systemui path: %s", __path);
        return strdup("/dev/null");
    }

    // If the path is already under a redirected root, leave it alone. This
    // must be checked first and against every rule: a path can legitimately
    // contain the /blackbox/ marker and still be a real engine path (e.g.
    // AndroidX ProcessLock joins another already-redirected absolute path
    // under its cache dir).
    for (auto &rule : relocate_rule) {
        size_t rlen = strlen(rule.relocatePath);
        if (strncmp(__path, rule.relocatePath, rlen) == 0 &&
            (__path[rlen] == '\0' || __path[rlen] == '/')) {
            return __path;
        }
    }
    for (auto &rule : relocate_rule) {
        const char *pos = strstr(__path, rule.targetPath);
        if (pos != nullptr) {
            size_t prefixLen = (size_t) (pos - __path);
            size_t tlen = strlen(rule.targetPath);
            size_t rlen = strlen(rule.relocatePath);
            size_t restLen = strlen(pos + tlen);
            char *ret = (char *) malloc(prefixLen + rlen + restLen + 1);
            if (ret == nullptr) return __path;
            memcpy(ret, __path, prefixLen);
            memcpy(ret + prefixLen, rule.relocatePath, rlen);
            memcpy(ret + prefixLen + rlen, pos + tlen, restLen + 1);
            return ret;
        }
    }
    return __path;
}

jstring IO::redirectPath(JNIEnv *env, jstring path) {




    return BoxCore::redirectPathString(env, path);
}

jobject IO::redirectPath(JNIEnv *env, jobject path) {






    return BoxCore::redirectPathFile(env, path);
}

void IO::addRule(const char *targetPath, const char *relocatePath) {
    IO::RelocateInfo info{};
    info.targetPath = targetPath;
    info.relocatePath = relocatePath;
    relocate_rule.push_back(info);
}

void IO::init(JNIEnv *env) {
    jclass tmpFile = env->FindClass("java/io/File");
    getAbsolutePathMethodId = env->GetMethodID(tmpFile, "getAbsolutePath", "()Ljava/lang/String;");
}

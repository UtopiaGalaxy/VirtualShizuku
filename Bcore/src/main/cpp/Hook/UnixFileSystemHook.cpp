



#include <IO.h>
#include "UnixFileSystemHook.h"
#import "JniHook/JniHook.h"
#include "BaseHook.h"
#include "../BoxCore.h"
#include <cstdint>


HOOK_JNI(jstring, canonicalize0, JNIEnv *env, jobject obj, jstring path) {
    jstring redirect = IO::redirectPath(env, path);
    jstring result = orig_canonicalize0(env, obj, redirect);
    // Do not leak /data/data/io.lq.pixelbox/... (host package and engine layout) to the app.
    return BoxCore::normalizePath(env, result);
}


HOOK_JNI(jint, getBooleanAttributes0, JNIEnv *env, jobject obj, jstring abspath) {
    jstring redirect = IO::redirectPath(env, abspath);
    return orig_getBooleanAttributes0(env, obj, redirect);
}


HOOK_JNI(jlong, getLastModifiedTime0, JNIEnv *env, jobject obj, jobject path) {
    jobject redirect = IO::redirectPath(env, path);
    return orig_getLastModifiedTime0(env, obj, redirect);
}


HOOK_JNI(jboolean, setPermission0, JNIEnv *env, jobject obj, jobject file, jint access,
         jboolean enable, jboolean owneronly) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_setPermission0(env, obj, redirect, access, enable, owneronly);
}


HOOK_JNI(jboolean, createFileExclusively0, JNIEnv *env, jobject obj, jstring path) {
    jstring redirect = IO::redirectPath(env, path);
    return orig_createFileExclusively0(env, obj, redirect);
}


HOOK_JNI(jobjectArray, list0, JNIEnv *env, jobject obj, jobject file) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_list0(env, obj, redirect);
}


HOOK_JNI(jboolean, createDirectory0, JNIEnv *env, jobject obj, jobject path) {
    jobject redirect = IO::redirectPath(env, path);
    return orig_createDirectory0(env, obj, redirect);
}


HOOK_JNI(jboolean, setLastModifiedTime0, JNIEnv *env, jobject obj, jobject file, jobject time) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_setLastModifiedTime0(env, obj, redirect, time);
}


HOOK_JNI(jboolean, setReadOnly0, JNIEnv *env, jobject obj, jobject file) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_setReadOnly0(env, obj, redirect);
}


HOOK_JNI(jlong, getSpace0, JNIEnv *env, jobject obj, jobject file, jint t) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_getSpace0(env, obj, redirect, t);
}


// NIO's UnixCopyFile.move stat()s both paths before calling rename0. Those
// stat/lstat calls also bypass java.io and operate on raw native-buffer
// addresses, so both must be redirected or Files.move fails before rename.
HOOK_JNI(void, nioStat0, JNIEnv *env, jclass clazz, jlong path, jobject attrs) {
    const char *p = reinterpret_cast<const char *>(static_cast<uintptr_t>(path));
    if (p == nullptr) { orig_nioStat0(env, clazz, path, attrs); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioStat0(env, clazz,
                  static_cast<jlong>(reinterpret_cast<uintptr_t>(rp)), attrs);
    if (rp != p) free((void *) rp);
}

HOOK_JNI(void, nioLstat0, JNIEnv *env, jclass clazz, jlong path, jobject attrs) {
    const char *p = reinterpret_cast<const char *>(static_cast<uintptr_t>(path));
    if (p == nullptr) { orig_nioLstat0(env, clazz, path, attrs); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioLstat0(env, clazz,
                   static_cast<jlong>(reinterpret_cast<uintptr_t>(rp)), attrs);
    if (rp != p) free((void *) rp);
}

// java.nio.file.Files.move (and DataStore's atomicMoveTo) bypasses
// java.io.File.rename and calls sun.nio.fs.UnixNativeDispatcher.rename0 with
// raw native-buffer addresses. Redirect those paths too, otherwise DataStore
// writes the .tmp file through FileOutputStream but the move targets the
// unredirected virtual path.
HOOK_JNI(void, nioRename0, JNIEnv *env, jclass clazz, jlong src, jlong dst) {
    const char *s = reinterpret_cast<const char *>(static_cast<uintptr_t>(src));
    const char *d = reinterpret_cast<const char *>(static_cast<uintptr_t>(dst));
    if (s == nullptr || d == nullptr) {
        orig_nioRename0(env, clazz, src, dst);
        return;
    }
    const char *rs = IO::redirectPath(s);
    const char *rd = IO::redirectPath(d);
    orig_nioRename0(env, clazz,
                    static_cast<jlong>(reinterpret_cast<uintptr_t>(rs)),
                    static_cast<jlong>(reinterpret_cast<uintptr_t>(rd)));
    if (rs != s) free((void *) rs);
    if (rd != d) free((void *) rd);
}

static jclass gDebugLogClass = nullptr;
static jmethodID gDebugLogAppend = nullptr;

HOOK_JNI(jint, logPrintlnNative, JNIEnv *env, jclass clazz, jint buf, jint priority,
         jstring tag, jstring msg) {
    jint result = orig_logPrintlnNative(env, clazz, buf, priority, tag, msg);
    if (gDebugLogClass != nullptr && gDebugLogAppend != nullptr &&
        (tag != nullptr || msg != nullptr)) {
        env->CallStaticVoidMethod(gDebugLogClass, gDebugLogAppend, buf, priority, tag, msg);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    return result;
}

void UnixFileSystemHook::init(JNIEnv *env) {
    const char *className = "java/io/UnixFileSystem";
    
    
    try {
        JniHook::HookJniFun(env, className, "canonicalize0", "(Ljava/lang/String;)Ljava/lang/String;",
                            (void *) new_canonicalize0, (void **) (&orig_canonicalize0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook canonicalize0, continuing without it");
    }
    



    
    
    try {
        JniHook::HookJniFun(env, className, "getLastModifiedTime0", "(Ljava/io/File;)J",
                            (void *) new_getLastModifiedTime0, (void **) (&orig_getLastModifiedTime0),
                            false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook getLastModifiedTime0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "setPermission0", "(Ljava/io/File;IZZ)Z",
                            (void *) new_setPermission0, (void **) (&orig_setPermission0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook setPermission0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "createFileExclusively0", "(Ljava/lang/String;)Z",
                            (void *) new_createFileExclusively0,
                            (void **) (&orig_createFileExclusively0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook createFileExclusively0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "list0", "(Ljava/io/File;)[Ljava/lang/String;",
                            (void *) new_list0, (void **) (&orig_list0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook list0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "createDirectory0", "(Ljava/io/File;)Z",
                            (void *) new_createDirectory0, (void **) (&orig_createDirectory0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook createDirectory0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "setLastModifiedTime0", "(Ljava/io/File;J)Z",
                            (void *) new_setLastModifiedTime0, (void **) (&orig_setLastModifiedTime0),
                            false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook setLastModifiedTime0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "setReadOnly0", "(Ljava/io/File;)Z",
                            (void *) new_setReadOnly0, (void **) (&orig_setReadOnly0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook setReadOnly0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "getSpace0", "(Ljava/io/File;I)J",
                            (void *) new_getSpace0, (void **) (&orig_getSpace0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook getSpace0, continuing without it");
    }

    // getBooleanAttributes0 backs File.exists/isDirectory/isFile/isHidden.
    // It was defined above but never registered, so those checks stat'ed the
    // real path: virtual external dirs (e.g. /storage/emulated/0/Android/
    // data/<pkg>/files) reported as missing even though writes via the
    // hooked list0/createDirectory0 landed in the redirected location.
    try {
        JniHook::HookJniFun(env, className, "getBooleanAttributes0", "(Ljava/lang/String;)I",
                            (void *) new_getBooleanAttributes0,
                            (void **) (&orig_getBooleanAttributes0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook getBooleanAttributes0, continuing without it");
    }

    try {
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "rename0", "(JJ)V",
                            (void *) new_nioRename0,
                            (void **) (&orig_nioRename0), true);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook UnixNativeDispatcher.rename0, continuing without it");
    }

    try {
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "stat0",
                            "(JLsun/nio/fs/UnixFileAttributes;)V",
                            (void *) new_nioStat0, (void **) (&orig_nioStat0), true);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook UnixNativeDispatcher.stat0, continuing without it");
    }

    try {
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "lstat0",
                            "(JLsun/nio/fs/UnixFileAttributes;)V",
                            (void *) new_nioLstat0, (void **) (&orig_nioLstat0), true);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook UnixNativeDispatcher.lstat0, continuing without it");
    }

    try {
        jclass debugLog = env->FindClass("top/niunaijun/blackbox/utils/VirtualDebugLog");
        if (debugLog != nullptr) {
            gDebugLogClass = (jclass) env->NewGlobalRef(debugLog);
            gDebugLogAppend = env->GetStaticMethodID(gDebugLogClass, "append",
                    "(IILjava/lang/String;Ljava/lang/String;)V");
        } else {
            env->ExceptionClear();
        }
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to resolve VirtualDebugLog");
    }

    try {
        JniHook::HookJniFun(env, "android/util/Log", "println_native",
                            "(IILjava/lang/String;Ljava/lang/String;)I",
                            (void *) new_logPrintlnNative,
                            (void **) (&orig_logPrintlnNative), true);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook Log.println_native, continuing without it");
    }

    // On Android 6+, File.canRead/canWrite/canExecute, length(), delete() and
    // renameTo() do NOT call UnixFileSystem native helpers named
    // checkAccess0/getLength0/delete0/rename0: they go through Libcore.os
    // (libcore.io.Os). OsStub redirects every String path argument passed to
    // that proxy, so those operations are covered there. Do not add hooks for
    // those names: JniHook silently clears the pending exception when the
    // method does not exist, which only looks like it fixed something.
}

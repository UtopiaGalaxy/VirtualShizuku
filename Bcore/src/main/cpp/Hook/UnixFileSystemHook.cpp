



#include <IO.h>
#include "UnixFileSystemHook.h"
#import "JniHook/JniHook.h"
#include "BaseHook.h"
#include "../BoxCore.h"
#include <cstdint>
#include <cstring>
#include <string>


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



static const char *nioPath(jlong address) {
    return reinterpret_cast<const char *>(static_cast<uintptr_t>(address));
}

static jlong nioAddress(const char *path) {
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(path));
}

static jbyteArray normalizeNioPathBytes(JNIEnv *env, jbyteArray bytes) {
    if (bytes == nullptr || env->ExceptionCheck()) return bytes;
    jsize len = env->GetArrayLength(bytes);
    if (len <= 0) return bytes;
    jbyte *data = env->GetByteArrayElements(bytes, nullptr);
    if (data == nullptr) return bytes;
    std::string path(reinterpret_cast<char *>(data), (size_t) len);
    env->ReleaseByteArrayElements(bytes, data, JNI_ABORT);
    jstring raw = env->NewStringUTF(path.c_str());
    if (raw == nullptr) {
        env->ExceptionClear();
        return bytes;
    }
    jstring normalized = BoxCore::normalizePath(env, raw);
    if (normalized == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(raw);
        return bytes;
    }
    const char *utf = env->GetStringUTFChars(normalized, nullptr);
    if (utf == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(raw);
        env->DeleteLocalRef(normalized);
        return bytes;
    }
    jsize outLen = (jsize) strlen(utf);
    jbyteArray out = env->NewByteArray(outLen);
    if (out != nullptr) {
        env->SetByteArrayRegion(out, 0, outLen,
                                reinterpret_cast<const jbyte *>(utf));
    }
    env->ReleaseStringUTFChars(normalized, utf);
    env->DeleteLocalRef(raw);
    env->DeleteLocalRef(normalized);
    return out != nullptr ? out : bytes;
}

#define NIO_FREE_REDIRECT(original, redirected) \
    do { if ((redirected) != (original)) free((void *) (redirected)); } while (0)

HOOK_JNI(jint, nioOpen0, JNIEnv *env, jclass clazz, jlong path, jint flags, jint mode) {
    const char *p = nioPath(path);
    if (p == nullptr) return orig_nioOpen0(env, clazz, path, flags, mode);
    const char *rp = IO::redirectPath(p);
    jint result = orig_nioOpen0(env, clazz, nioAddress(rp), flags, mode);
    NIO_FREE_REDIRECT(p, rp);
    return result;
}

HOOK_JNI(jint, nioOpenat0, JNIEnv *env, jclass clazz, jint dirfd, jlong path,
         jint flags, jint mode) {
    const char *p = nioPath(path);
    if (p == nullptr) return orig_nioOpenat0(env, clazz, dirfd, path, flags, mode);
    const char *rp = IO::redirectPath(p);
    jint result = orig_nioOpenat0(env, clazz, dirfd, nioAddress(rp), flags, mode);
    NIO_FREE_REDIRECT(p, rp);
    return result;
}

HOOK_JNI(void, nioAccess0, JNIEnv *env, jclass clazz, jlong path, jint mode) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioAccess0(env, clazz, path, mode); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioAccess0(env, clazz, nioAddress(rp), mode);
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(jbyteArray, nioRealpath0, JNIEnv *env, jclass clazz, jlong path) {
    const char *p = nioPath(path);
    if (p == nullptr) return orig_nioRealpath0(env, clazz, path);
    const char *rp = IO::redirectPath(p);
    jbyteArray result = orig_nioRealpath0(env, clazz, nioAddress(rp));
    NIO_FREE_REDIRECT(p, rp);
    return normalizeNioPathBytes(env, result);
}

HOOK_JNI(jbyteArray, nioReadlink0, JNIEnv *env, jclass clazz, jlong path) {
    const char *p = nioPath(path);
    if (p == nullptr) return orig_nioReadlink0(env, clazz, path);
    const char *rp = IO::redirectPath(p);
    jbyteArray result = orig_nioReadlink0(env, clazz, nioAddress(rp));
    NIO_FREE_REDIRECT(p, rp);
    return normalizeNioPathBytes(env, result);
}

HOOK_JNI(void, nioMkdir0, JNIEnv *env, jclass clazz, jlong path, jint mode) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioMkdir0(env, clazz, path, mode); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioMkdir0(env, clazz, nioAddress(rp), mode);
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(void, nioRmdir0, JNIEnv *env, jclass clazz, jlong path) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioRmdir0(env, clazz, path); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioRmdir0(env, clazz, nioAddress(rp));
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(void, nioUnlink0, JNIEnv *env, jclass clazz, jlong path) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioUnlink0(env, clazz, path); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioUnlink0(env, clazz, nioAddress(rp));
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(void, nioUnlinkat0, JNIEnv *env, jclass clazz, jint dirfd, jlong path,
         jint flags) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioUnlinkat0(env, clazz, dirfd, path, flags); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioUnlinkat0(env, clazz, dirfd, nioAddress(rp), flags);
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(jlong, nioOpendir0, JNIEnv *env, jclass clazz, jlong path) {
    const char *p = nioPath(path);
    if (p == nullptr) return orig_nioOpendir0(env, clazz, path);
    const char *rp = IO::redirectPath(p);
    jlong result = orig_nioOpendir0(env, clazz, nioAddress(rp));
    NIO_FREE_REDIRECT(p, rp);
    return result;
}

HOOK_JNI(jlong, nioFopen0, JNIEnv *env, jclass clazz, jlong path, jlong mode) {
    const char *p = nioPath(path);
    if (p == nullptr) return orig_nioFopen0(env, clazz, path, mode);
    const char *rp = IO::redirectPath(p);
    jlong result = orig_nioFopen0(env, clazz, nioAddress(rp), mode);
    NIO_FREE_REDIRECT(p, rp);
    return result;
}

HOOK_JNI(void, nioRenameat0, JNIEnv *env, jclass clazz, jint olddirfd, jlong oldpath,
         jint newdirfd, jlong newpath) {
    const char *op = nioPath(oldpath);
    const char *np = nioPath(newpath);
    if (op == nullptr || np == nullptr) {
        orig_nioRenameat0(env, clazz, olddirfd, oldpath, newdirfd, newpath);
        return;
    }
    const char *rop = IO::redirectPath(op);
    const char *rnp = IO::redirectPath(np);
    orig_nioRenameat0(env, clazz, olddirfd, nioAddress(rop), newdirfd, nioAddress(rnp));
    NIO_FREE_REDIRECT(op, rop);
    NIO_FREE_REDIRECT(np, rnp);
}

HOOK_JNI(void, nioChmod0, JNIEnv *env, jclass clazz, jlong path, jint mode) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioChmod0(env, clazz, path, mode); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioChmod0(env, clazz, nioAddress(rp), mode);
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(void, nioUtimes0, JNIEnv *env, jclass clazz, jlong path, jlong atime,
         jlong mtime) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioUtimes0(env, clazz, path, atime, mtime); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioUtimes0(env, clazz, nioAddress(rp), atime, mtime);
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(void, nioSymlink0, JNIEnv *env, jclass clazz, jlong link, jlong target) {
    const char *lp = nioPath(link);
    const char *tp = nioPath(target);
    if (lp == nullptr || tp == nullptr) {
        orig_nioSymlink0(env, clazz, link, target);
        return;
    }
    const char *rlp = IO::redirectPath(lp);
    const char *rtp = IO::redirectPath(tp);
    orig_nioSymlink0(env, clazz, nioAddress(rlp), nioAddress(rtp));
    NIO_FREE_REDIRECT(lp, rlp);
    NIO_FREE_REDIRECT(tp, rtp);
}

HOOK_JNI(void, nioLink0, JNIEnv *env, jclass clazz, jlong existing, jlong newlink) {
    const char *ep = nioPath(existing);
    const char *np = nioPath(newlink);
    if (ep == nullptr || np == nullptr) {
        orig_nioLink0(env, clazz, existing, newlink);
        return;
    }
    const char *rep = IO::redirectPath(ep);
    const char *rnp = IO::redirectPath(np);
    orig_nioLink0(env, clazz, nioAddress(rep), nioAddress(rnp));
    NIO_FREE_REDIRECT(ep, rep);
    NIO_FREE_REDIRECT(np, rnp);
}

HOOK_JNI(void, nioStatvfs0, JNIEnv *env, jclass clazz, jlong path, jobject attrs) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioStatvfs0(env, clazz, path, attrs); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioStatvfs0(env, clazz, nioAddress(rp), attrs);
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(jlong, nioPathconf0, JNIEnv *env, jclass clazz, jlong path, jint name) {
    const char *p = nioPath(path);
    if (p == nullptr) return orig_nioPathconf0(env, clazz, path, name);
    const char *rp = IO::redirectPath(p);
    jlong result = orig_nioPathconf0(env, clazz, nioAddress(rp), name);
    NIO_FREE_REDIRECT(p, rp);
    return result;
}

HOOK_JNI(void, nioFstatat0, JNIEnv *env, jclass clazz, jint dirfd, jlong path,
         jint flags, jobject attrs) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioFstatat0(env, clazz, dirfd, path, flags, attrs); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioFstatat0(env, clazz, dirfd, nioAddress(rp), flags, attrs);
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(void, nioChown0, JNIEnv *env, jclass clazz, jlong path, jint uid, jint gid) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioChown0(env, clazz, path, uid, gid); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioChown0(env, clazz, nioAddress(rp), uid, gid);
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(void, nioLchown0, JNIEnv *env, jclass clazz, jlong path, jint uid, jint gid) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioLchown0(env, clazz, path, uid, gid); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioLchown0(env, clazz, nioAddress(rp), uid, gid);
    NIO_FREE_REDIRECT(p, rp);
}

HOOK_JNI(void, nioMknod0, JNIEnv *env, jclass clazz, jlong path, jint mode, jlong dev) {
    const char *p = nioPath(path);
    if (p == nullptr) { orig_nioMknod0(env, clazz, path, mode, dev); return; }
    const char *rp = IO::redirectPath(p);
    orig_nioMknod0(env, clazz, nioAddress(rp), mode, dev);
    NIO_FREE_REDIRECT(p, rp);
}

#undef NIO_FREE_REDIRECT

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
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "open0",
                            "(JII)I", (void *) new_nioOpen0, (void **) (&orig_nioOpen0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "openat0",
                            "(IJII)I", (void *) new_nioOpenat0, (void **) (&orig_nioOpenat0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "access0",
                            "(JI)V", (void *) new_nioAccess0, (void **) (&orig_nioAccess0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "realpath0",
                            "(J)[B", (void *) new_nioRealpath0, (void **) (&orig_nioRealpath0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "readlink0",
                            "(J)[B", (void *) new_nioReadlink0, (void **) (&orig_nioReadlink0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "mkdir0",
                            "(JI)V", (void *) new_nioMkdir0, (void **) (&orig_nioMkdir0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "rmdir0",
                            "(J)V", (void *) new_nioRmdir0, (void **) (&orig_nioRmdir0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "unlink0",
                            "(J)V", (void *) new_nioUnlink0, (void **) (&orig_nioUnlink0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "unlinkat0",
                            "(IJI)V", (void *) new_nioUnlinkat0, (void **) (&orig_nioUnlinkat0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "opendir0",
                            "(J)J", (void *) new_nioOpendir0, (void **) (&orig_nioOpendir0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "fopen0",
                            "(JJ)J", (void *) new_nioFopen0, (void **) (&orig_nioFopen0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "renameat0",
                            "(IJIJ)V", (void *) new_nioRenameat0, (void **) (&orig_nioRenameat0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "chmod0",
                            "(JI)V", (void *) new_nioChmod0, (void **) (&orig_nioChmod0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "utimes0",
                            "(JJJ)V", (void *) new_nioUtimes0, (void **) (&orig_nioUtimes0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "symlink0",
                            "(JJ)V", (void *) new_nioSymlink0, (void **) (&orig_nioSymlink0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "link0",
                            "(JJ)V", (void *) new_nioLink0, (void **) (&orig_nioLink0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "statvfs0",
                            "(JLsun/nio/fs/UnixFileStoreAttributes;)V",
                            (void *) new_nioStatvfs0, (void **) (&orig_nioStatvfs0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "pathconf0",
                            "(JI)J", (void *) new_nioPathconf0, (void **) (&orig_nioPathconf0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "fstatat0",
                            "(IJILsun/nio/fs/UnixFileAttributes;)V",
                            (void *) new_nioFstatat0, (void **) (&orig_nioFstatat0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "chown0",
                            "(JII)V", (void *) new_nioChown0, (void **) (&orig_nioChown0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "lchown0",
                            "(JII)V", (void *) new_nioLchown0, (void **) (&orig_nioLchown0), true);
        JniHook::HookJniFun(env, "sun/nio/fs/UnixNativeDispatcher", "mknod0",
                            "(JIJ)V", (void *) new_nioMknod0, (void **) (&orig_nioMknod0), true);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook remaining UnixNativeDispatcher methods");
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

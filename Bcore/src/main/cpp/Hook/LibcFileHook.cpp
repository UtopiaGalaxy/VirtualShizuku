#include "LibcFileHook.h"

#include <IO.h>
#include <Log.h>
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <mutex>
#include <unistd.h>
#include <sys/stat.h>

#include "../Dobby/dobby.h"
#include "../xdl.h"

// Last-resort path redirection at the libc boundary. The JNI hooks cover
// java.nio's UnixNativeDispatcher entry points, but vendor ART builds or
// future libcore versions may resolve NIO file calls differently. These hooks
// guarantee that the actual syscall receives the redirected path whenever the
// Java layer missed it.
//
// Only container virtual prefixes are rewritten; already-redirected engine
// paths and ordinary system paths are passed through unchanged.
static int (*orig_stat)(const char *, struct stat *);
static int (*orig_lstat)(const char *, struct stat *);
static int (*orig_rename)(const char *, const char *);
static int (*orig_unlink)(const char *);
static int (*orig_access)(const char *, int);

static bool is_debug_target(const char *path) {
    return path != nullptr && strstr(path, "preferences_pb") != nullptr;
}

static int hook_stat(const char *path, struct stat *buf) {
    const char *rp = IO::redirectPath(path);
    if (is_debug_target(path)) ALOGD("LibcFileHook stat %s -> %s", path, rp);
    int r = orig_stat(rp, buf);
    int e = errno;
    if (rp != path) free((void *) rp);
    errno = e;
    return r;
}

static int hook_lstat(const char *path, struct stat *buf) {
    const char *rp = IO::redirectPath(path);
    if (is_debug_target(path)) ALOGD("LibcFileHook lstat %s -> %s", path, rp);
    int r = orig_lstat(rp, buf);
    int e = errno;
    if (rp != path) free((void *) rp);
    errno = e;
    return r;
}

static int hook_rename(const char *oldpath, const char *newpath) {
    const char *rop = IO::redirectPath(oldpath);
    const char *rnp = IO::redirectPath(newpath);
    if (is_debug_target(oldpath) || is_debug_target(newpath)) {
        ALOGD("LibcFileHook rename %s -> %s | %s -> %s", oldpath, rop, newpath, rnp);
    }
    int r = orig_rename(rop, rnp);
    int e = errno;
    if (rop != oldpath) free((void *) rop);
    if (rnp != newpath) free((void *) rnp);
    errno = e;
    return r;
}

static int hook_unlink(const char *path) {
    const char *rp = IO::redirectPath(path);
    if (is_debug_target(path)) ALOGD("LibcFileHook unlink %s -> %s", path, rp);
    int r = orig_unlink(rp);
    int e = errno;
    if (rp != path) free((void *) rp);
    errno = e;
    return r;
}

static int hook_access(const char *path, int mode) {
    const char *rp = IO::redirectPath(path);
    int r = orig_access(rp, mode);
    int e = errno;
    if (rp != path) free((void *) rp);
    errno = e;
    return r;
}

static std::once_flag g_once;

static void hook_one(void *handle, const char *name, void *replacement, void **original) {
    void *sym = xdl_dsym(handle, name, nullptr);
    if (sym == nullptr) {
        ALOGD("LibcFileHook: symbol not found: %s", name);
        return;
    }
    int r = DobbyHook(sym, replacement, original);
    ALOGD("LibcFileHook: hook %s => %d", name, r);
}

void LibcFileHook::init() {
    std::call_once(g_once, []() {
        void *handle = xdl_open("libc.so", XDL_DEFAULT);
        if (handle == nullptr) {
            ALOGD("LibcFileHook: unable to open libc.so");
            return;
        }
        hook_one(handle, "stat", (void *) hook_stat, (void **) &orig_stat);
        hook_one(handle, "lstat", (void *) hook_lstat, (void **) &orig_lstat);
        hook_one(handle, "rename", (void *) hook_rename, (void **) &orig_rename);
        hook_one(handle, "unlink", (void *) hook_unlink, (void **) &orig_unlink);
        hook_one(handle, "access", (void *) hook_access, (void **) &orig_access);
        xdl_close(handle);
    });
}

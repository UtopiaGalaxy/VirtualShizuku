#include "LibcFileHook.h"

#include <IO.h>
#include <Log.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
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
static int (*orig_open)(const char *, int, ...);
static int (*orig_open64)(const char *, int, ...);
static int (*orig_openat)(int, const char *, int, ...);
static int (*orig_openat64)(int, const char *, int, ...);
static int (*orig_open_2)(const char *, int);

static bool is_debug_target(const char *path) {
    return path != nullptr && strstr(path, "preferences_pb") != nullptr;
}

static bool is_apk_probe(const char *path) {
    return path != nullptr && (strstr(path, ".apk") != nullptr
            || strstr(path, "libappops") != nullptr);
}

// A relative pathname opened against a non-AT_FDCWD directory must keep its
// meaning; only absolute paths can be matched against container IO rules.
static const char *redirect_absolute(const char *path) {
    if (path == nullptr || path[0] != '/') return path;
    return IO::redirectPath(path);
}

static mode_t open_mode_from_varargs(int flags, va_list args) {
    bool needs_mode = (flags & O_CREAT) != 0;
#ifdef O_TMPFILE
    needs_mode = needs_mode || ((flags & O_TMPFILE) == O_TMPFILE);
#endif
    if (!needs_mode) return 0;
    return (mode_t) va_arg(args, int);
}

static int hook_open(const char *pathname, int flags, ...) {
    va_list args;
    va_start(args, flags);
    mode_t mode = open_mode_from_varargs(flags, args);
    va_end(args);

    const char *rp = redirect_absolute(pathname);
    if (is_apk_probe(pathname)) {
        ALOGD("LibcFileHook open %s -> %s", pathname, rp);
    }
    int r = orig_open(rp, flags, mode);
    int e = errno;
    if (rp != pathname) free((void *) rp);
    errno = e;
    return r;
}

static int hook_open64(const char *pathname, int flags, ...) {
    va_list args;
    va_start(args, flags);
    mode_t mode = open_mode_from_varargs(flags, args);
    va_end(args);

    const char *rp = redirect_absolute(pathname);
    if (is_apk_probe(pathname)) {
        ALOGD("LibcFileHook open64 %s -> %s", pathname, rp);
    }
    int r = orig_open64(rp, flags, mode);
    int e = errno;
    if (rp != pathname) free((void *) rp);
    errno = e;
    return r;
}

static int hook_openat(int dirfd, const char *pathname, int flags, ...) {
    va_list args;
    va_start(args, flags);
    mode_t mode = open_mode_from_varargs(flags, args);
    va_end(args);

    const char *rp = redirect_absolute(pathname);
    if (is_apk_probe(pathname)) {
        ALOGD("LibcFileHook openat %s -> %s", pathname, rp);
    }
    int r = orig_openat(dirfd, rp, flags, mode);
    int e = errno;
    if (rp != pathname) free((void *) rp);
    errno = e;
    return r;
}

static int hook_openat64(int dirfd, const char *pathname, int flags, ...) {
    va_list args;
    va_start(args, flags);
    mode_t mode = open_mode_from_varargs(flags, args);
    va_end(args);

    const char *rp = redirect_absolute(pathname);
    if (is_apk_probe(pathname)) {
        ALOGD("LibcFileHook openat64 %s -> %s", pathname, rp);
    }
    int r = orig_openat64(dirfd, rp, flags, mode);
    int e = errno;
    if (rp != pathname) free((void *) rp);
    errno = e;
    return r;
}

static int hook_open_2(const char *pathname, int flags) {
    const char *rp = redirect_absolute(pathname);
    if (is_apk_probe(pathname)) {
        ALOGD("LibcFileHook __open_2 %s -> %s", pathname, rp);
    }
    int r = orig_open_2(rp, flags);
    int e = errno;
    if (rp != pathname) free((void *) rp);
    errno = e;
    return r;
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
static void *hooked_symbols[16];
static size_t hooked_symbol_count = 0;

static void hook_one(void *handle, const char *name, void *replacement, void **original) {
    void *sym = xdl_dsym(handle, name, nullptr);
    if (sym == nullptr) {
        ALOGD("LibcFileHook: symbol not found: %s", name);
        return;
    }
    for (size_t i = 0; i < hooked_symbol_count; i++) {
        if (hooked_symbols[i] == sym) {
            ALOGD("LibcFileHook: %s shares address with an already hooked symbol, skipping", name);
            return;
        }
    }
    int r = DobbyHook(sym, replacement, original);
    ALOGD("LibcFileHook: hook %s => %d", name, r);
    if (r == 0 && hooked_symbol_count < 16) {
        hooked_symbols[hooked_symbol_count++] = sym;
    }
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
        hook_one(handle, "open", (void *) hook_open, (void **) &orig_open);
        hook_one(handle, "open64", (void *) hook_open64, (void **) &orig_open64);
        hook_one(handle, "openat", (void *) hook_openat, (void **) &orig_openat);
        hook_one(handle, "openat64", (void *) hook_openat64, (void **) &orig_openat64);
        hook_one(handle, "__open_2", (void *) hook_open_2, (void **) &orig_open_2);
        xdl_close(handle);
    });
}

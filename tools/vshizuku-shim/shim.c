/*
 * Tiny freestanding client for the VirtualShizuku shell shims.
 *
 * The old shims started /system/bin/app_process (ART) for every command,
 * which costs ~700ms per command on the test device. This helper only uses
 * raw Linux syscalls, so each shim invocation is a few milliseconds.
 *
 * Protocol (big endian) matches VirtualShizukuProcessService.handleShim():
 *   request : frame(package), frame(cwd), int argc,
 *             argc x frame(argv[i]), frame(stdin)
 *   response: frame(stdout), frame(stderr), int exitCode
 */

typedef unsigned char u8;
typedef unsigned int u32;
typedef __SIZE_TYPE__ usize;

#if defined(__aarch64__)
#define NR_read 63
#define NR_write 64
#define NR_getcwd 17
#define NR_socket 198
#define NR_connect 203
#define NR_execve 221
#define NR_exit_group 94
#elif defined(__arm__)
#define NR_read 3
#define NR_write 4
#define NR_getcwd 183
#define NR_socket 281
#define NR_connect 283
#define NR_execve 11
#define NR_exit_group 248
#else
#error unsupported architecture
#endif

#define MAX_STDIN_BYTES (16 * 1024 * 1024)

static u8 g_stdin[MAX_STDIN_BYTES];
static u8 g_copy[8192];
static char g_cwd[4096];
/* Keep a non-empty data segment before the large BSS (avoids a file-backed
 * zero-filesz PT_LOAD mapping past EOF, which faults with SIGBUS). */
volatile u32 g_shim_data_anchor = 1;

void *memcpy(void *dst, const void *src, usize n) {
    u8 *d = (u8 *) dst;
    const u8 *s = (const u8 *) src;
    while (n--) *d++ = *s++;
    return dst;
}

void *memmove(void *dst, const void *src, usize n) {
    u8 *d = (u8 *) dst;
    const u8 *s = (const u8 *) src;
    if (d < s) {
        while (n--) *d++ = *s++;
    } else {
        d += n;
        s += n;
        while (n--) *--d = *--s;
    }
    return dst;
}

void *memset(void *dst, int c, usize n) {
    u8 *d = (u8 *) dst;
    while (n--) *d++ = (u8) c;
    return dst;
}

usize strlen(const char *s) {
    const char *p = s;
    while (*p) p++;
    return (usize) (p - s);
}

int strcmp(const char *a, const char *b) {
    while (*a && *a == *b) { a++; b++; }
    return (int) (u8) *a - (int) (u8) *b;
}

int strncmp(const char *a, const char *b, usize n) {
    while (n && *a && *a == *b) { a++; b++; n--; }
    if (!n) return 0;
    return (int) (u8) *a - (int) (u8) *b;
}

#ifdef __arm__
void __aeabi_memcpy(void *d, const void *s, usize n) { memcpy(d, s, n); }
void __aeabi_memcpy4(void *d, const void *s, usize n) { memcpy(d, s, n); }
void __aeabi_memcpy8(void *d, const void *s, usize n) { memcpy(d, s, n); }
void __aeabi_memset(void *d, usize n, int c) { memset(d, c, n); }
void __aeabi_memclr(void *d, usize n) { memset(d, 0, n); }
void __aeabi_memclr4(void *d, usize n) { memset(d, 0, n); }
void __aeabi_memclr8(void *d, usize n) { memset(d, 0, n); }
#endif

static inline long sys3(long n, long a, long b, long c) {
#if defined(__aarch64__)
    register long x8 __asm__("x8") = n;
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2)
                     : "memory", "cc");
    return x0;
#else
    register long r7 __asm__("r7") = n;
    register long r0 __asm__("r0") = a;
    register long r1 __asm__("r1") = b;
    register long r2 __asm__("r2") = c;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r7), "r"(r1), "r"(r2)
                     : "memory", "cc");
    return r0;
#endif
}

static inline long sys1(long n, long a) {
    return sys3(n, a, 0, 0);
}

static inline long sys2(long n, long a, long b) {
    return sys3(n, a, b, 0);
}

static void __attribute__((noreturn)) die(int code) {
    sys1(NR_exit_group, code);
    for (;;) {}
}

static void put_be32(u8 *b, u32 v) {
    b[0] = (u8) (v >> 24);
    b[1] = (u8) (v >> 16);
    b[2] = (u8) (v >> 8);
    b[3] = (u8) v;
}

static u32 get_be32(const u8 *b) {
    return ((u32) b[0] << 24) | ((u32) b[1] << 16)
            | ((u32) b[2] << 8) | (u32) b[3];
}

static int write_all(int fd, const void *buf, usize len) {
    const u8 *p = (const u8 *) buf;
    while (len > 0) {
        long r = sys3(NR_write, fd, (long) p, (long) len);
        if (r < 0) {
            if (r == -4) continue; // EINTR
            return -1;
        }
        if (r == 0) return -1;
        p += r;
        len -= (usize) r;
    }
    return 0;
}

static int read_all(int fd, void *buf, usize len) {
    u8 *p = (u8 *) buf;
    while (len > 0) {
        long r = sys3(NR_read, fd, (long) p, (long) len);
        if (r < 0) {
            if (r == -4) continue;
            return -1;
        }
        if (r == 0) return -1;
        p += r;
        len -= (usize) r;
    }
    return 0;
}

static void write_err(const char *msg) {
    write_all(2, msg, strlen(msg));
    write_all(2, "\n", 1);
}

static const char *get_env(char **envp, const char *name) {
    usize n = strlen(name);
    if (envp == 0) return 0;
    for (char **e = envp; *e; e++) {
        if (strncmp(*e, name, n) == 0 && (*e)[n] == '=') return *e + n + 1;
    }
    return 0;
}

static const char *base_name(const char *path) {
    const char *base = path;
    for (const char *p = path; *p; p++) {
        if (*p == '/') base = p + 1;
    }
    return base;
}

static int starts_with(const char *s, const char *prefix) {
    while (*prefix) {
        if (*s++ != *prefix++) return 0;
    }
    return 1;
}

static int command_reads_stdin(const char *cmd, int argc, char **argv) {
    if (strcmp(cmd, "cat") == 0) {
        if (argc == 1) return 1;
        for (int i = 1; i < argc; i++) {
            if (strcmp(argv[i], "-") == 0) return 1;
        }
        return 0;
    }
    if (strcmp(cmd, "head") == 0 || strcmp(cmd, "tail") == 0) {
        int files = 0;
        for (int i = 1; i < argc; i++) {
            const char *a = argv[i];
            if (strcmp(a, "-n") == 0 || strcmp(a, "-c") == 0) { i++; continue; }
            if (a[0] == '-' && a[1] != 0) continue;
            files++;
            if (strcmp(a, "-") == 0) return 1;
        }
        return files == 0;
    }
    if (strcmp(cmd, "wc") == 0) {
        int files = 0;
        for (int i = 1; i < argc; i++) {
            const char *a = argv[i];
            if (a[0] == '-' && a[1] != 0) continue;
            files++;
            if (strcmp(a, "-") == 0) return 1;
        }
        return files == 0;
    }
    if (strcmp(cmd, "grep") == 0) {
        int files = 0;
        int pattern_seen = 0;
        for (int i = 1; i < argc; i++) {
            const char *a = argv[i];
            if (strcmp(a, "-m") == 0 || strcmp(a, "-e") == 0
                    || strcmp(a, "-A") == 0 || strcmp(a, "-B") == 0
                    || strcmp(a, "-C") == 0) {
                if (strcmp(a, "-e") == 0) pattern_seen = 1;
                i++;
                continue;
            }
            if (a[0] == '-' && a[1] != 0) {
                if (starts_with(a, "-e") && a[2] != 0) pattern_seen = 1;
                continue;
            }
            if (!pattern_seen) { pattern_seen = 1; continue; }
            files++;
            if (strcmp(a, "-") == 0) return 1;
        }
        return files == 0;
    }
    return 0;
}

static int read_stdin(void) {
    usize total = 0;
    while (total < MAX_STDIN_BYTES) {
        long r = sys3(NR_read, 0, (long) (g_stdin + total),
                      (long) (MAX_STDIN_BYTES - total));
        if (r < 0) {
            if (r == -4) continue;
            break;
        }
        if (r == 0) break;
        total += (usize) r;
    }
    return (int) total;
}

static int send_frame(int fd, const void *data, usize len) {
    u8 hdr[4];
    put_be32(hdr, (u32) len);
    if (write_all(fd, hdr, 4) < 0) return -1;
    if (len > 0 && write_all(fd, data, len) < 0) return -1;
    return 0;
}

static int send_int(int fd, u32 v) {
    u8 hdr[4];
    put_be32(hdr, v);
    return write_all(fd, hdr, 4);
}

static int recv_frame_to_fd(int fd, int out_fd) {
    u8 hdr[4];
    if (read_all(fd, hdr, 4) < 0) return -1;
    u32 len = get_be32(hdr);
    while (len > 0) {
        usize chunk = len > sizeof(g_copy) ? sizeof(g_copy) : (usize) len;
        if (read_all(fd, g_copy, chunk) < 0) return -1;
        if (write_all(out_fd, g_copy, chunk) < 0) return -1;
        len -= (u32) chunk;
    }
    return 0;
}

static int logcat_is_streaming(int argc, char **argv) {
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "-d") == 0 || strcmp(argv[i], "-t") == 0
                || strcmp(argv[i], "-c") == 0) return 0;
    }
    return 1;
}

static void exec_logcat_legacy(int argc, char **argv, char **envp, const char *apk) {
    static char *newargv[128];
    int n = 0;
    newargv[n++] = "/system/bin/app_process";
    newargv[n++] = "-cp";
    newargv[n++] = (char *) apk;
    newargv[n++] = "/system/bin";
    newargv[n++] = "top.niunaijun.blackboxa.virtualshizuku.ShimMain";
    newargv[n++] = "logcat";
    for (int i = 1; i < argc && n < 126; i++) newargv[n++] = argv[i];
    newargv[n] = 0;
    sys3(NR_execve, (long) "/system/bin/app_process", (long) newargv, (long) envp);
    write_err("virtualshizuku-shim: cannot exec logcat helper");
    die(127);
}

static int connect_shell(void) {
    long fd = sys3(NR_socket, 1 /* AF_UNIX */, 1 /* SOCK_STREAM */, 0);
    if (fd < 0) return -1;
    struct {
        unsigned short family;
        char path[108];
    } addr;
    const char *name = "virtualshizuku-shell";
    usize name_len = strlen(name);
    memset(&addr, 0, sizeof(addr));
    addr.family = 1;
    addr.path[0] = 0;
    memcpy(addr.path + 1, name, name_len);
    long len = 2 + 1 + (long) name_len;
    if (sys3(NR_connect, fd, (long) &addr, len) < 0) return -1;
    return (int) fd;
}

int main(int argc, char **argv, char **envp) {
    if (argv == 0 || argc < 1 || argv[0] == 0) return 127;
    if (argc >= 2 && strcmp(argv[1], "--selftest") == 0) return 0;

    const char *cmd = base_name(argv[0]);
    const char *pkg = get_env(envp, "VSHIZUKU_PACKAGE");
    if (pkg == 0 || pkg[0] == 0) pkg = "unknown";

    if (strcmp(cmd, "logcat") == 0 && logcat_is_streaming(argc, argv)) {
        const char *apk = get_env(envp, "VSHIZUKU_APK");
        if (apk != 0 && apk[0] != 0) {
            exec_logcat_legacy(argc, argv, envp, apk);
        }
    }

    long cw = sys3(NR_getcwd, (long) g_cwd, (long) sizeof(g_cwd), 0);
    if (cw <= 0) {
        g_cwd[0] = '/';
        g_cwd[1] = 0;
    } else {
        g_cwd[sizeof(g_cwd) - 1] = 0;
    }

    int stdin_len = command_reads_stdin(cmd, argc, argv) ? read_stdin() : 0;
    int fd = connect_shell();
    if (fd < 0) {
        write_err("virtualshizuku-shim: cannot connect to shell service");
        return 127;
    }

    if (send_frame(fd, pkg, strlen(pkg)) < 0
            || send_frame(fd, g_cwd, strlen(g_cwd)) < 0
            || send_int(fd, (u32) argc) < 0) {
        write_err("virtualshizuku-shim: request failed");
        return 127;
    }
    if (send_frame(fd, cmd, strlen(cmd)) < 0) {
        write_err("virtualshizuku-shim: request failed");
        return 127;
    }
    for (int i = 1; i < argc; i++) {
        const char *arg = argv[i] != 0 ? argv[i] : "";
        if (send_frame(fd, arg, strlen(arg)) < 0) {
            write_err("virtualshizuku-shim: request failed");
            return 127;
        }
    }
    if (send_frame(fd, g_stdin, (usize) stdin_len) < 0) {
        write_err("virtualshizuku-shim: request failed");
        return 127;
    }

    if (recv_frame_to_fd(fd, 1) < 0) return 127;
    if (recv_frame_to_fd(fd, 2) < 0) return 127;
    u8 code_buf[4];
    if (read_all(fd, code_buf, 4) < 0) return 127;
    return (int) get_be32(code_buf);
}

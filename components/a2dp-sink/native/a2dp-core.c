#define _GNU_SOURCE
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <sched.h>
#include <signal.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/mman.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <sys/xattr.h>
#include <time.h>
#include <unistd.h>

/* ---- Paths & constants (must match yunluo_hyperos_fixes v1.2.0+) ---- */

#define DEFAULT_MODDIR          "/data/adb/modules/yunluo_hyperos_fixes"
#define LOG_FILE                "/data/adb/a2dp_sink_yunluo.log"
#define HELPER_LOG              "/data/local/tmp/a2dp_sink_yunluo.helper.log"
#define MODE_MARKER             "/data/adb/a2dp_sink_yunluo.disabled"
#define CONCURRENT_MARKER       "/data/adb/a2dp_sink_yunluo.concurrent"
#define PREV_MODE_MARKER        "/data/adb/a2dp_sink_yunluo.prev_mode"
#define AUTOPAIR_MARKER         "/data/adb/a2dp_sink_yunluo.autopair"
#define GUARD_LOCKS_FILE        "/data/adb/a2dp_sink_yunluo.guard_locks"
#define WRAPPER_BIN             "/data/adb/a2dp-sink-yunluo"
#define HELPER_DEX_TMP          "/data/local/tmp/a2dp_sink_yunluo.dex"
#define HELPER_SINK_FLAG        "/data/local/tmp/a2dp_sink_yunluo.sink"
#define HELPER_CONCURRENT_FLAG  "/data/local/tmp/a2dp_sink_yunluo.concurrent"
#define HELPER_SOURCE_FLAG      "/data/local/tmp/a2dp_sink_yunluo.source"
#define HELPER_AUTOPAIR_FLAG    "/data/local/tmp/a2dp_sink_yunluo.autopair"
#define HELPER_PID              "/data/local/tmp/a2dp_sink_yunluo.helper.pid"
#define HELPER_CONNECTED_FILE   "/data/local/tmp/a2dp_sink_yunluo.connected"
#define HELPER_WAKE_FIFO        "/data/local/tmp/a2dp_sink_yunluo.wake"
#define PATCHED_JNI             "/data/adb/a2dp_sink_libbluetooth_jni.so"
#define PATCHED_META            "/data/adb/a2dp_sink_libbluetooth_jni.meta"
#define PATCHED_SRC_JNI         "/data/adb/a2dp_source_libbluetooth_jni.so"
#define PATCHED_SRC_META        "/data/adb/a2dp_source_libbluetooth_jni.meta"
#define BT_JNI                  "/apex/com.android.bt/lib64/libbluetooth_jni.so"

#define OVERLAY_PKG             "com.android.shell:A2dpSinkFocus"
#define OVERLAY_TARGET          "com.android.bluetooth"
#define OVERLAY_RES             "com.android.bluetooth:bool/a2dp_sink_automatically_request_audio_focus"

#define HOOK_PKG                "io.github.yunluo.hyperosfixes"
#define HOOK_VER                150
#define ENABLE_SOURCE_OPUS      0

#define GLOBAL_MODE_KEY         "a2dp_sink_yunluo_mode"
#define GLOBAL_SEARCHABLE_KEY   "a2dp_sink_yunluo_searchable"
#define GLOBAL_BUSY_KEY         "a2dp_sink_yunluo_busy"
#define GLOBAL_CMD_KEY          "a2dp_sink_yunluo_cmd"

#define ANDROID_CMD             "/system/bin/cmd"
#define ANDROID_SVC             "/system/bin/svc"
#define ANDROID_AM              "/system/bin/am"
#define ANDROID_PM              "/system/bin/pm"
#define ANDROID_DUMPSYS         "/system/bin/dumpsys"
#define ANDROID_APP_PROCESS     "/system/bin/app_process"
#define ANDROID_SH              "/system/bin/sh"
#define LSPD_CLI                "/data/adb/lspd/cli"
#define SELINUX_LIB_CTX         "u:object_r:system_lib_file:s0"
#define SELINUX_SHELL_DATA_CTX  "u:object_r:shell_data_file:s0"

#define MODE_SINK               0
#define MODE_SOURCE             1
#define MODE_CONCURRENT         2

static char g_moddir[PATH_MAX] = DEFAULT_MODDIR;
static char g_resetprop[PATH_MAX] = "";
static bool g_resetprop_checked = false;
static bool g_busy_trap_active = false;

/* ---- Minimal self-contained SHA-256 (FIPS 180-4, zero OpenSSL dependency) ---- */

typedef struct {
    uint8_t data[64];
    uint32_t datalen;
    uint64_t bitlen;
    uint32_t state[8];
} sha256_ctx_t;

static const uint32_t K256[64] = {
    0x428a2f98u,0x71374491u,0xb5c0fbcfu,0xe9b5dba5u,0x3956c25bu,0x59f111f1u,0x923f82a4u,0xab1c5ed5u,
    0xd807aa98u,0x12835b01u,0x243185beu,0x550c7dc3u,0x72be5d74u,0x80deb1feu,0x9bdc06a7u,0xc19bf174u,
    0xe49b69c1u,0xefbe4786u,0x0fc19dc6u,0x240ca1ccu,0x2de92c6fu,0x4a7484aau,0x5cb0a9dcu,0x76f988dau,
    0x983e5152u,0xa831c66du,0xb00327c8u,0xbf597fc7u,0xc6e00bf3u,0xd5a79147u,0x06ca6351u,0x14292967u,
    0x27b70a85u,0x2e1b2138u,0x4d2c6dfcu,0x53380d13u,0x650a7354u,0x766a0abbu,0x81c2c92eu,0x92722c85u,
    0xa2bfe8a1u,0xa81a664bu,0xc24b8b70u,0xc76c51a3u,0xd192e819u,0xd6990624u,0xf40e3585u,0x106aa070u,
    0x19a4c116u,0x1e376c08u,0x2748774cu,0x34b0bcb5u,0x391c0cb3u,0x4ed8aa4au,0x5b9cca4fu,0x682e6ff3u,
    0x748f82eeu,0x78a5636fu,0x84c87814u,0x8cc70208u,0x90befffau,0xa4506cebu,0xbef9a3f7u,0xc67178f2u
};

static inline uint32_t ror32(uint32_t x, uint32_t n) { return (x >> n) | (x << (32u - n)); }

static void sha256_transform(sha256_ctx_t *ctx, const uint8_t d[64]) {
    uint32_t m[64], a, b, c, dd, e, f, g, h, t1, t2;
    for (int i = 0, j = 0; i < 16; ++i, j += 4)
        m[i] = ((uint32_t)d[j] << 24) | ((uint32_t)d[j + 1] << 16) | ((uint32_t)d[j + 2] << 8) | (uint32_t)d[j + 3];
    for (int i = 16; i < 64; ++i) {
        uint32_t s0 = ror32(m[i - 15], 7) ^ ror32(m[i - 15], 18) ^ (m[i - 15] >> 3);
        uint32_t s1 = ror32(m[i - 2], 17) ^ ror32(m[i - 2], 19) ^ (m[i - 2] >> 10);
        m[i] = m[i - 16] + s0 + m[i - 7] + s1;
    }
    a = ctx->state[0]; b = ctx->state[1]; c = ctx->state[2]; dd = ctx->state[3];
    e = ctx->state[4]; f = ctx->state[5]; g = ctx->state[6]; h = ctx->state[7];
    for (int i = 0; i < 64; ++i) {
        uint32_t S1 = ror32(e, 6) ^ ror32(e, 11) ^ ror32(e, 25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        t1 = h + S1 + ch + K256[i] + m[i];
        uint32_t S0 = ror32(a, 2) ^ ror32(a, 13) ^ ror32(a, 22);
        uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
        t2 = S0 + maj;
        h = g; g = f; f = e; e = dd + t1; dd = c; c = b; b = a; a = t1 + t2;
    }
    ctx->state[0] += a; ctx->state[1] += b; ctx->state[2] += c; ctx->state[3] += dd;
    ctx->state[4] += e; ctx->state[5] += f; ctx->state[6] += g; ctx->state[7] += h;
}

static void sha256_hex(const uint8_t *buf, size_t len, char out[65]) {
    sha256_ctx_t ctx;
    ctx.datalen = 0;
    ctx.bitlen = (uint64_t)len * 8u;
    ctx.state[0] = 0x6a09e667u; ctx.state[1] = 0xbb67ae85u;
    ctx.state[2] = 0x3c6ef372u; ctx.state[3] = 0xa54ff53au;
    ctx.state[4] = 0x510e527fu; ctx.state[5] = 0x9b05688cu;
    ctx.state[6] = 0x1f83d9abu; ctx.state[7] = 0x5be0cd19u;

    size_t i = 0;
    while (i + 64 <= len) {
        sha256_transform(&ctx, buf + i);
        i += 64;
    }
    size_t rem = len - i;
    if (rem > 0) memcpy(ctx.data, buf + i, rem);
    ctx.data[rem++] = 0x80;
    if (rem > 56) {
        while (rem < 64) ctx.data[rem++] = 0;
        sha256_transform(&ctx, ctx.data);
        rem = 0;
    }
    while (rem < 56) ctx.data[rem++] = 0;
    for (int j = 0; j < 8; ++j)
        ctx.data[56 + j] = (uint8_t)(ctx.bitlen >> (56 - j * 8));
    sha256_transform(&ctx, ctx.data);

    static const char hx[] = "0123456789abcdef";
    for (int s = 0; s < 8; ++s) {
        for (int b = 3; b >= 0; --b) {
            uint8_t v = (uint8_t)(ctx.state[s] >> (b * 8));
            out[(s * 4 + (3 - b)) * 2]     = hx[v >> 4];
            out[(s * 4 + (3 - b)) * 2 + 1] = hx[v & 0xf];
        }
    }
    out[64] = '\0';
}

static bool sha256_file_hex(const char *path, char out[65]) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size < 0) { close(fd); return false; }
    if (st.st_size == 0) {
        close(fd);
        sha256_hex((const uint8_t *)"", 0, out);
        return true;
    }
    size_t sz = (size_t)st.st_size;
    void *m = mmap(NULL, sz, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (m == MAP_FAILED) return false;
    sha256_hex((const uint8_t *)m, sz, out);
    munmap(m, sz);
    return true;
}

/* ---- Generic utilities ---- */

static void msleep(int ms) {
    struct timespec ts = { ms / 1000, (long)(ms % 1000) * 1000000L };
    while (nanosleep(&ts, &ts) == -1 && errno == EINTR) {}
}

static uint64_t monotonic_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)(ts.tv_nsec / 1000000L);
}

static bool file_exists(const char *p) {
    struct stat st;
    return stat(p, &st) == 0;
}

static bool dir_exists(const char *p) {
    struct stat st;
    return stat(p, &st) == 0 && S_ISDIR(st.st_mode);
}

static bool file_exec(const char *p) {
    return access(p, X_OK) == 0;
}

static char *trim_ws(char *s) {
    while (*s && isspace((unsigned char)*s)) s++;
    size_t n = strlen(s);
    while (n > 0 && isspace((unsigned char)s[n - 1])) s[--n] = '\0';
    return s;
}

static void mkdir_p(const char *path, mode_t mode) {
    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s", path);
    size_t len = strlen(tmp);
    while (len > 1 && tmp[len - 1] == '/') tmp[--len] = '\0';
    for (char *p = tmp + 1; *p; ++p) {
        if (*p == '/') {
            *p = '\0';
            mkdir(tmp, mode);
            *p = '/';
        }
    }
    mkdir(tmp, mode);
}

static void touch_file(const char *path, mode_t mode) {
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, mode);
    if (fd >= 0) close(fd);
}

static bool write_text_file(const char *path, const char *text, mode_t mode) {
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, mode);
    if (fd < 0) return false;
    size_t n = strlen(text), off = 0;
    while (off < n) {
        ssize_t w = write(fd, text + off, n - off);
        if (w < 0) {
            if (errno == EINTR) continue;
            close(fd);
            return false;
        }
        off += (size_t)w;
    }
    close(fd);
    return true;
}

static char *read_file_alloc(const char *path, size_t max_bytes, size_t *out_len) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return NULL;
    size_t cap = 4096, len = 0;
    char *buf = malloc(cap + 1);
    if (!buf) { close(fd); return NULL; }
    for (;;) {
        if (len == cap) {
            if (cap >= max_bytes) break;
            size_t ncap = cap * 2;
            if (ncap > max_bytes) ncap = max_bytes;
            char *nb = realloc(buf, ncap + 1);
            if (!nb) break;
            buf = nb;
            cap = ncap;
        }
        ssize_t r = read(fd, buf + len, cap - len);
        if (r > 0) {
            len += (size_t)r;
        } else if (r == 0) {
            break;
        } else if (errno != EINTR) {
            free(buf);
            close(fd);
            return NULL;
        }
    }
    close(fd);
    buf[len] = '\0';
    if (out_len) *out_len = len;
    return buf;
}

static void trim_log_file(const char *path, off_t max_bytes, int keep_lines) {
    struct stat st;
    if (stat(path, &st) != 0 || st.st_size <= max_bytes) return;
    size_t len = 0;
    char *data = read_file_alloc(path, (size_t)st.st_size + 1, &len);
    if (!data) { touch_file(path, 0644); return; }
    int lines = 0;
    size_t pos = len;
    if (pos > 0 && data[pos - 1] == '\n') pos--;
    while (pos > 0) {
        if (data[pos - 1] == '\n') {
            lines++;
            if (lines >= keep_lines) break;
        }
        pos--;
    }
    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    if (write_text_file(tmp, data + pos, 0644)) rename(tmp, path);
    else unlink(tmp);
    free(data);
}

static void log_msg(const char *fmt, ...) {
    trim_log_file(LOG_FILE, 262144, 200);
    int fd = open(LOG_FILE, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0644);
    if (fd < 0) return;
    time_t now = time(NULL);
    struct tm tmv;
    localtime_r(&now, &tmv);
    char line[2048];
    int p = snprintf(line, sizeof(line), "[%04d-%02d-%02d %02d:%02d:%02d] ",
                     tmv.tm_year + 1900, tmv.tm_mon + 1, tmv.tm_mday,
                     tmv.tm_hour, tmv.tm_min, tmv.tm_sec);
    if (p < 0) p = 0;
    va_list ap;
    va_start(ap, fmt);
    int m = vsnprintf(line + p, sizeof(line) - (size_t)p - 2, fmt, ap);
    va_end(ap);
    if (m < 0) m = 0;
    size_t total = (size_t)p + (size_t)m;
    if (total >= sizeof(line) - 1) total = sizeof(line) - 2;
    line[total++] = '\n';
    (void)write(fd, line, total);
    close(fd);
}

static void set_selinux_ctx(const char *path, const char *ctx) {
    if (setxattr(path, "security.selinux", ctx, strlen(ctx) + 1, 0) == 0) return;
    /* Rare filesystem fallback */
    if (file_exec("/system/bin/chcon")) {
        pid_t pid = fork();
        if (pid == 0) {
            int dn = open("/dev/null", O_RDWR);
            if (dn >= 0) { dup2(dn, 0); dup2(dn, 1); dup2(dn, 2); if (dn > 2) close(dn); }
            char *av[] = { "/system/bin/chcon", (char *)ctx, (char *)path, NULL };
            execv("/system/bin/chcon", av);
            _exit(127);
        } else if (pid > 0) {
            int st = 0;
            while (waitpid(pid, &st, 0) < 0 && errno == EINTR) {}
        }
    }
}

static bool copy_file_atomic(const char *src, const char *dst, uid_t uid, gid_t gid, mode_t mode, const char *ctx) {
    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s.tmp", dst);
    int in = open(src, O_RDONLY | O_CLOEXEC);
    if (in < 0) return false;
    int out = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, mode);
    if (out < 0) { close(in); return false; }

    uint8_t buf[65536];
    for (;;) {
        ssize_t r = read(in, buf, sizeof(buf));
        if (r == 0) break;
        if (r < 0) {
            if (errno == EINTR) continue;
            close(in); close(out); unlink(tmp); return false;
        }
        size_t off = 0;
        while (off < (size_t)r) {
            ssize_t w = write(out, buf + off, (size_t)r - off);
            if (w < 0) {
                if (errno == EINTR) continue;
                close(in); close(out); unlink(tmp); return false;
            }
            off += (size_t)w;
        }
    }
    close(in);
    fchown(out, uid, gid);
    fchmod(out, mode);
    close(out);
    if (ctx) set_selinux_ctx(tmp, ctx);
    if (rename(tmp, dst) != 0) { unlink(tmp); return false; }
    if (ctx) set_selinux_ctx(dst, ctx);
    return true;
}

static bool files_equal(const char *a, const char *b) {
    struct stat sa, sb;
    if (stat(a, &sa) != 0 || stat(b, &sb) != 0) return false;
    if (sa.st_size != sb.st_size) return false;
    int fa = open(a, O_RDONLY | O_CLOEXEC);
    int fb = open(b, O_RDONLY | O_CLOEXEC);
    if (fa < 0 || fb < 0) { if (fa >= 0) close(fa); if (fb >= 0) close(fb); return false; }
    uint8_t ba[32768], bb[32768];
    bool eq = true;
    for (;;) {
        ssize_t ra = read(fa, ba, sizeof(ba));
        ssize_t rb = read(fb, bb, sizeof(bb));
        if (ra != rb) { eq = false; break; }
        if (ra <= 0) { if (ra < 0) eq = false; break; }
        if (memcmp(ba, bb, (size_t)ra) != 0) { eq = false; break; }
    }
    close(fa); close(fb);
    return eq;
}

/* ---- Subprocess runner with timeout & clean /dev/null stdin (SELinux safe) ---- */

static int run_exec_capture(char *const argv[], char *out, size_t out_sz, int timeout_ms, bool log_output) {
    int pfd[2] = { -1, -1 };
    if (out || log_output) {
        if (pipe2(pfd, O_CLOEXEC) != 0) return -1;
    }
    pid_t pid = fork();
    if (pid < 0) {
        if (pfd[0] >= 0) close(pfd[0]);
        if (pfd[1] >= 0) close(pfd[1]);
        return -1;
    }
    if (pid == 0) {
        int dn = open("/dev/null", O_RDWR);
        if (dn >= 0) dup2(dn, 0);
        if (pfd[1] >= 0) {
            dup2(pfd[1], 1);
            dup2(pfd[1], 2);
            close(pfd[0]);
            close(pfd[1]);
        } else if (dn >= 0) {
            dup2(dn, 1);
            dup2(dn, 2);
        }
        if (dn > 2) close(dn);
        execv(argv[0], argv);
        _exit(127);
    }
    if (pfd[1] >= 0) close(pfd[1]);

    char local_buf[4096];
    char *dst = out ? out : local_buf;
    size_t dst_cap = out ? out_sz : sizeof(local_buf);
    size_t pos = 0;
    if (dst && dst_cap > 0) dst[0] = '\0';

    if (pfd[0] >= 0) {
        int fl = fcntl(pfd[0], F_GETFL, 0);
        if (fl >= 0) fcntl(pfd[0], F_SETFL, fl | O_NONBLOCK);
    }

    uint64_t start = monotonic_ms();
    int status = 0;
    bool exited = false;
    bool pipe_eof = (pfd[0] < 0);

    while (!exited || !pipe_eof) {
        if (!pipe_eof) {
            char tmp[16384];
            for (;;) {
                ssize_t r = read(pfd[0], tmp, sizeof(tmp));
                if (r > 0) {
                    if (dst && pos < dst_cap - 1) {
                        size_t cp = (size_t)r;
                        if (cp > dst_cap - 1 - pos) cp = dst_cap - 1 - pos;
                        memcpy(dst + pos, tmp, cp);
                        pos += cp;
                        dst[pos] = '\0';
                    }
                } else if (r == 0) {
                    pipe_eof = true;
                    break;
                } else if (errno == EINTR) {
                    continue;
                } else {
                    if (errno != EAGAIN) pipe_eof = true;
                    break;
                }
            }
        }
        if (!exited) {
            pid_t w = waitpid(pid, &status, WNOHANG);
            if (w == pid) exited = true;
            else if (w < 0 && errno != EINTR) exited = true;
        }
        if ((!exited || !pipe_eof) && timeout_ms > 0 && (monotonic_ms() - start) >= (uint64_t)timeout_ms) {
            kill(pid, SIGKILL);
            while (waitpid(pid, &status, 0) < 0 && errno == EINTR) {}
            exited = true;
            break;
        }
        if (!exited || !pipe_eof) msleep(5);
    }
    if (pfd[0] >= 0) close(pfd[0]);

    if (log_output && pos > 0) {
        char *copy = strdup(dst);
        if (copy) {
            char *t = trim_ws(copy);
            char *line = t;
            while (line && *line) {
                char *nl = strchr(line, '\n');
                if (nl) *nl = '\0';
                char *lt = trim_ws(line);
                if (*lt) log_msg("%s", lt);
                line = nl ? nl + 1 : NULL;
            }
            free(copy);
        }
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    return -1;
}

static int run_sh_cmd(const char *script, char *out, size_t out_sz, int timeout_ms) {
    char *av[] = { ANDROID_SH, "-c", (char *)script, NULL };
    return run_exec_capture(av, out, out_sz, timeout_ms, false);
}

/* ---- Properties via resetprop / /system/bin/getprop ---- */

static const char *find_resetprop(void) {
    if (g_resetprop_checked) return g_resetprop[0] ? g_resetprop : NULL;
    g_resetprop_checked = true;
    static const char *const cands[] = {
        "/data/adb/ksu/bin/resetprop",
        "/data/adb/ap/bin/resetprop",
        "/data/adb/magisk/resetprop",
        "/debug_ramdisk/resetprop",
        "/system/bin/resetprop",
        NULL
    };
    for (int i = 0; cands[i]; ++i) {
        if (file_exec(cands[i])) {
            snprintf(g_resetprop, sizeof(g_resetprop), "%s", cands[i]);
            return g_resetprop;
        }
    }
    const char *path = getenv("PATH");
    if (path) {
        char *dup = strdup(path);
        if (dup) {
            char *save = NULL;
            for (char *tok = strtok_r(dup, ":", &save); tok; tok = strtok_r(NULL, ":", &save)) {
                char p[PATH_MAX];
                snprintf(p, sizeof(p), "%s/resetprop", tok);
                if (file_exec(p)) {
                    snprintf(g_resetprop, sizeof(g_resetprop), "%s", p);
                    free(dup);
                    return g_resetprop;
                }
            }
            free(dup);
        }
    }
    return NULL;
}

static bool prop_set(const char *k, const char *v) {
    const char *rp = find_resetprop();
    if (!rp) return false;
    char *av[] = { (char *)rp, (char *)k, (char *)v, NULL };
    return run_exec_capture(av, NULL, 0, 3000, false) == 0;
}

static void prop_del(const char *k) {
    const char *rp = find_resetprop();
    if (!rp) return;
    char *av[] = { (char *)rp, "--delete", (char *)k, NULL };
    (void)run_exec_capture(av, NULL, 0, 3000, false);
}

static void prop_get(const char *k, char *out, size_t out_sz) {
    out[0] = '\0';
    char *av[] = { "/system/bin/getprop", (char *)k, NULL };
    run_exec_capture(av, out, out_sz, 2000, false);
    char *t = trim_ws(out);
    if (t != out) memmove(out, t, strlen(t) + 1);
}

/* ---- Settings.Global via /system/bin/cmd settings (no /bin/sh wrapper) ---- */

static void put_global(const char *k, const char *v) {
    char *av[] = { ANDROID_CMD, "settings", "put", "global", (char *)k, (char *)v, NULL };
    (void)run_exec_capture(av, NULL, 0, 3000, false);
}

static void delete_global(const char *k) {
    char *av[] = { ANDROID_CMD, "settings", "delete", "global", (char *)k, NULL };
    (void)run_exec_capture(av, NULL, 0, 3000, false);
}

/* ---- Mode & markers ---- */

static int current_mode(void) {
    if (file_exists(MODE_MARKER)) return MODE_SOURCE;
    if (file_exists(CONCURRENT_MARKER)) return MODE_CONCURRENT;
    return MODE_SINK;
}

static const char *mode_name(int m) {
    switch (m) {
        case MODE_SOURCE: return "source";
        case MODE_CONCURRENT: return "concurrent";
        default: return "sink";
    }
}

static int parse_mode_str(const char *s) {
    if (!s) return -1;
    if (!strcmp(s, "sink") || !strcmp(s, "on") || !strcmp(s, "enable") || !strcmp(s, "enabled") || !strcmp(s, "input"))
        return MODE_SINK;
    if (!strcmp(s, "source") || !strcmp(s, "off") || !strcmp(s, "disable") || !strcmp(s, "disabled") || !strcmp(s, "output"))
        return MODE_SOURCE;
    if (!strcmp(s, "concurrent") || !strcmp(s, "both") || !strcmp(s, "dual"))
        return MODE_CONCURRENT;
    return -1;
}

static bool autopair_enabled(void) {
    return file_exists(AUTOPAIR_MARKER);
}

static void sync_global_state(int busy) {
    int m = current_mode();
    int gs = (m != MODE_SOURCE && autopair_enabled()) ? 1 : 0;
    put_global(GLOBAL_MODE_KEY, mode_name(m));
    put_global(GLOBAL_SEARCHABLE_KEY, gs ? "1" : "0");
    put_global(GLOBAL_BUSY_KEY, busy ? "1" : "0");
}

static bool g_restore_flags_on_exit = false;
static void sync_helper_flags(void);

static void on_exit_clear_busy(void) {
    if (g_restore_flags_on_exit) {
        g_restore_flags_on_exit = false;
        sync_helper_flags();
    }
    if (g_busy_trap_active) {
        g_busy_trap_active = false;
        sync_global_state(0);
    }
}

static void write_wrapper_bin(void) {
    mkdir_p("/data/adb", 0700);
    static const char content[] =
        "#!/system/bin/sh\n"
        "if [ -f /data/adb/modules/yunluo_hyperos_fixes/update ] && [ -x /data/adb/modules_update/yunluo_hyperos_fixes/bin/a2dp-core ]; then\n"
        "    exec /data/adb/modules_update/yunluo_hyperos_fixes/bin/a2dp-core \"$@\"\n"
        "elif [ -x /data/adb/modules/yunluo_hyperos_fixes/bin/a2dp-core ]; then\n"
        "    exec /data/adb/modules/yunluo_hyperos_fixes/bin/a2dp-core \"$@\"\n"
        "elif [ -x /data/adb/modules_update/yunluo_hyperos_fixes/bin/a2dp-core ]; then\n"
        "    exec /data/adb/modules_update/yunluo_hyperos_fixes/bin/a2dp-core \"$@\"\n"
        "elif [ -f /data/adb/modules/yunluo_hyperos_fixes/a2dp_action.sh ]; then\n"
        "    exec /system/bin/sh /data/adb/modules/yunluo_hyperos_fixes/a2dp_action.sh \"$@\"\n"
        "fi\n"
        "echo \"yunluo_hyperos_fixes A2DP handler not found.\" >&2\n"
        "exit 1\n";
    write_text_file(WRAPPER_BIN, content, 0755);
    chmod(WRAPPER_BIN, 0755);
}

/* ---- Overlay control ---- */

static bool overlay_lookup_true(void) {
    char out[256];
    char *av[] = { ANDROID_CMD, "overlay", "lookup", "--user", "0", OVERLAY_TARGET, OVERLAY_RES, NULL };
    run_exec_capture(av, out, sizeof(out), 3000, false);
    char *t = trim_ws(out);
    /* Check last line */
    char *last = strrchr(t, '\n');
    if (last) t = trim_ws(last + 1);
    return !strcmp(t, "true");
}

static bool overlay_has_pkg(void) {
    char out[4096];
    char *av[] = { ANDROID_CMD, "overlay", "list", "--user", "0", OVERLAY_TARGET, NULL };
    run_exec_capture(av, out, sizeof(out), 3000, false);
    return strstr(out, "A2dpSinkFocus") != NULL;
}

static bool ensure_audio_focus_overlay(void) {
    if (!file_exec(ANDROID_CMD)) return false;
    if (overlay_lookup_true()) return true;
    if (overlay_has_pkg()) {
        char *en[] = { ANDROID_CMD, "overlay", "enable", "--user", "0", OVERLAY_PKG, NULL };
        run_exec_capture(en, NULL, 0, 3000, true);
        if (overlay_lookup_true()) return true;
    }
    char *fab[] = { ANDROID_CMD, "overlay", "fabricate", "--target", OVERLAY_TARGET,
                    "--name", "A2dpSinkFocus", OVERLAY_RES, "0x12", "0xffffffff", NULL };
    run_exec_capture(fab, NULL, 0, 4000, true);
    char *en[] = { ANDROID_CMD, "overlay", "enable", "--user", "0", OVERLAY_PKG, NULL };
    run_exec_capture(en, NULL, 0, 3000, true);
    return overlay_lookup_true();
}

static bool disable_audio_focus_overlay(void) {
    if (!file_exec(ANDROID_CMD)) return false;
    if (!overlay_has_pkg()) return true;
    char *dis[] = { ANDROID_CMD, "overlay", "disable", "--user", "0", OVERLAY_PKG, NULL };
    run_exec_capture(dis, NULL, 0, 3000, true);
    return true;
}

/* ---- /proc helpers: mountinfo, maps, pids ---- */

static bool ns_has_mount(const char *pid_str, const char *target, const char *src_base) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%s/mountinfo", pid_str);
    FILE *fp = fopen(path, "re");
    if (!fp) return false;
    char line[2048];
    bool found = false;
    size_t blen = src_base ? strlen(src_base) : 0;
    while (fgets(line, sizeof(line), fp)) {
        char *fields[6] = { 0 };
        int nf = 0;
        char *p = line;
        while (*p && nf < 6) {
            while (*p == ' ' || *p == '\t') p++;
            if (!*p) break;
            fields[nf++] = p;
            while (*p && *p != ' ' && *p != '\t' && *p != '\n') p++;
            if (*p) *p++ = '\0';
        }
        if (nf >= 5 && !strcmp(fields[4], target)) {
            if (!src_base || blen == 0) {
                found = true;
                break;
            }
            size_t rlen = strlen(fields[3]);
            if (rlen >= blen + 1 && fields[3][rlen - blen - 1] == '/' &&
                !strcmp(fields[3] + rlen - blen, src_base)) {
                found = true;
                break;
            }
        }
    }
    fclose(fp);
    return found;
}

static bool proc_read_cmdline(const char *pid_str, char *buf, size_t sz, size_t *out_len) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%s/cmdline", pid_str);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t r = read(fd, buf, sz - 1);
    close(fd);
    if (r <= 0) return false;
    buf[r] = '\0';
    if (out_len) *out_len = (size_t)r;
    return true;
}

static int find_pids_by_argv0(const char *exact_name, pid_t *out, int max_out) {
    DIR *d = opendir("/proc");
    if (!d) return 0;
    struct dirent *de;
    int n = 0;
    while ((de = readdir(d)) != NULL && n < max_out) {
        if (!isdigit((unsigned char)de->d_name[0])) continue;
        char cmd[512];
        size_t len = 0;
        if (!proc_read_cmdline(de->d_name, cmd, sizeof(cmd), &len)) continue;
        const char *b = strrchr(cmd, '/');
        b = b ? b + 1 : cmd;
        if (!strcmp(b, exact_name)) {
            out[n++] = (pid_t)atoi(de->d_name);
        }
    }
    closedir(d);
    return n;
}

static bool is_helper_daemon_cmdline(const char *cmd, size_t len) {
    if (len == 0) return false;
    /* Split NUL-separated argv tokens */
    const char *toks[12];
    int nt = 0;
    size_t i = 0;
    while (i < len && nt < 12) {
        if (cmd[i] == '\0') { i++; continue; }
        toks[nt++] = cmd + i;
        while (i < len && cmd[i] != '\0') i++;
    }
    if (nt < 4) return false;
    const char *b0 = strrchr(toks[0], '/');
    b0 = b0 ? b0 + 1 : toks[0];
    if (strcmp(b0, "app_process") && strcmp(b0, "app_process64")) return false;
    /* Format: app_process /system/bin A2dpHelperMain daemon ... */
    for (int k = 1; k + 1 < nt && k <= 4; ++k) {
        if ((!strcmp(toks[k], "A2dpHelperMain") || !strcmp(toks[k], "A2dpSinkHelper")) &&
            !strcmp(toks[k + 1], "daemon")) {
            return true;
        }
    }
    return false;
}

static bool is_helper_logcat_cmdline(const char *cmd, size_t len) {
    if (len == 0) return false;
    char flat[1024];
    size_t n = len < sizeof(flat) - 1 ? len : sizeof(flat) - 1;
    for (size_t i = 0; i < n; ++i) flat[i] = cmd[i] ? cmd[i] : ' ';
    flat[n] = '\0';
    const char *sp = strchr(flat, ' ');
    size_t a0_len = sp ? (size_t)(sp - flat) : n;
    char a0[256];
    if (a0_len >= sizeof(a0)) return false;
    memcpy(a0, flat, a0_len);
    a0[a0_len] = '\0';
    const char *b0 = strrchr(a0, '/');
    b0 = b0 ? b0 + 1 : a0;
    if (strcmp(b0, "logcat")) return false;
    return (strstr(flat, "A2dpSinkStateMachine") || strstr(flat, "A2dpSinkStreamHandler") ||
            strstr(flat, "HeadsetStateMachine")) && strstr(flat, "-T");
}

static pid_t find_helper_daemon_pid(void) {
    char *pid_txt = read_file_alloc(HELPER_PID, 128, NULL);
    if (pid_txt) {
        char *t = trim_ws(pid_txt);
        pid_t p = (pid_t)atoi(t);
        free(pid_txt);
        if (p > 1) {
            char ps[32], cmd[1024];
            size_t len = 0;
            snprintf(ps, sizeof(ps), "%d", (int)p);
            if (proc_read_cmdline(ps, cmd, sizeof(cmd), &len) && is_helper_daemon_cmdline(cmd, len)) {
                return p;
            }
        }
    }
    DIR *d = opendir("/proc");
    if (!d) return -1;
    struct dirent *de;
    pid_t found = -1;
    while ((de = readdir(d)) != NULL) {
        if (!isdigit((unsigned char)de->d_name[0])) continue;
        char cmd[1024];
        size_t len = 0;
        if (proc_read_cmdline(de->d_name, cmd, sizeof(cmd), &len) && is_helper_daemon_cmdline(cmd, len)) {
            found = (pid_t)atoi(de->d_name);
            break;
        }
    }
    closedir(d);
    return found;
}

typedef struct { pid_t pid; pid_t ppid; bool want; } proc_node_t;

static void kill_helper_tree(void) {
    pid_t root_hint = -1;
    char *pid_txt = read_file_alloc(HELPER_PID, 128, NULL);
    if (pid_txt) {
        root_hint = (pid_t)atoi(trim_ws(pid_txt));
        free(pid_txt);
    }

    proc_node_t nodes[1024];
    int n = 0;
    DIR *d = opendir("/proc");
    if (d) {
        struct dirent *de;
        while ((de = readdir(d)) != NULL && n < 1024) {
            if (!isdigit((unsigned char)de->d_name[0])) continue;
            pid_t pid = (pid_t)atoi(de->d_name);
            pid_t ppid = 0;
            char spath[64];
            snprintf(spath, sizeof(spath), "/proc/%s/stat", de->d_name);
            char *st = read_file_alloc(spath, 512, NULL);
            if (st) {
                char *rp = strrchr(st, ')');
                if (rp && rp[1] == ' ') {
                    char state_ch = 0;
                    sscanf(rp + 2, "%c %d", &state_ch, &ppid);
                }
                free(st);
            }
            bool want = (root_hint > 1 && pid == root_hint);
            if (!want) {
                char cmd[1024];
                size_t len = 0;
                if (proc_read_cmdline(de->d_name, cmd, sizeof(cmd), &len)) {
                    if (is_helper_daemon_cmdline(cmd, len) || is_helper_logcat_cmdline(cmd, len)) {
                        want = true;
                    }
                }
            }
            nodes[n].pid = pid;
            nodes[n].ppid = ppid;
            nodes[n].want = want;
            n++;
        }
        closedir(d);
    }

    bool changed = true;
    while (changed) {
        changed = false;
        for (int i = 0; i < n; ++i) {
            if (nodes[i].want) continue;
            for (int j = 0; j < n; ++j) {
                if (nodes[j].want && nodes[i].ppid == nodes[j].pid && nodes[j].pid > 1) {
                    nodes[i].want = true;
                    changed = true;
                    break;
                }
            }
        }
    }
    pid_t me = getpid();
    for (int i = 0; i < n; ++i) {
        if (nodes[i].want && nodes[i].pid > 1 && nodes[i].pid != me) {
            kill(nodes[i].pid, SIGTERM);
        }
    }
    unlink(HELPER_PID);
}

/* ---- Native libbluetooth_jni.so byte-signature patcher (mmap + in-memory) ---- */

static uint32_t read_le32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static void write_le32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xffu);
    p[1] = (uint8_t)((v >> 8) & 0xffu);
    p[2] = (uint8_t)((v >> 16) & 0xffu);
    p[3] = (uint8_t)((v >> 24) & 0xffu);
}

static bool patch_u32_mem(uint8_t *buf, size_t len, size_t off, uint32_t exp, uint32_t val, const char *lbl) {
    if (off + 4 > len) {
        log_msg("ERROR: %s offset %zu out of range", lbl, off);
        return false;
    }
    uint32_t cur = read_le32(buf + off);
    if (cur != exp) {
        log_msg("ERROR: %s unexpected bytes 0x%08x at %zu (expected 0x%08x)", lbl, cur, off, exp);
        return false;
    }
    write_le32(buf + off, val);
    return read_le32(buf + off) == val;
}

static bool find_stock_bt_jni(char out[PATH_MAX]) {
    DIR *d = opendir("/apex");
    if (d) {
        struct dirent *de;
        while ((de = readdir(d)) != NULL) {
            if (strncmp(de->d_name, "com.android.bt@", 15) == 0) {
                char p[PATH_MAX];
                snprintf(p, sizeof(p), "/apex/%s/lib64/libbluetooth_jni.so", de->d_name);
                if (file_exists(p)) {
                    snprintf(out, PATH_MAX, "%s", p);
                    closedir(d);
                    return true;
                }
            }
        }
        closedir(d);
    }
    if (file_exists(BT_JNI) && !ns_has_mount("self", BT_JNI, NULL)) {
        snprintf(out, PATH_MAX, "%s", BT_JNI);
        return true;
    }
    return false;
}

static bool find_codec_guard(const uint8_t *buf, size_t len, size_t *out_off, uint32_t *out_exp, uint32_t *out_new) {
    static const uint8_t exact16[16] = {
        0x48,0x43,0x82,0x52,0x1f,0x21,0x35,0x6b,0xa1,0x02,0x00,0x54,0x80,0x02,0x00,0xb5
    };
    const uint8_t *p = buf;
    size_t rem = len;
    int cnt = 0;
    size_t hit_off = 0;
    while (rem >= sizeof(exact16)) {
        const uint8_t *h = memmem(p, rem, exact16, sizeof(exact16));
        if (!h) break;
        hit_off = (size_t)(h - buf) + 8;
        cnt++;
        p = h + 1;
        rem = len - (size_t)(p - buf);
    }
    if (cnt == 1) {
        *out_off = hit_off;
        *out_exp = 0x540002a1u; /* a1 02 00 54 */
        *out_new = 0x14000015u; /* 15 00 00 14 */
        return true;
    }

    /* Fallback: scan mov w0..w15, #0x121a (`?? 43 82 52`) */
    static const uint8_t pat3[3] = { 0x43, 0x82, 0x52 };
    p = buf; rem = len; cnt = 0;
    uint32_t fb_exp = 0, fb_new = 0;
    while (rem >= sizeof(pat3)) {
        const uint8_t *h = memmem(p, rem, pat3, sizeof(pat3));
        if (!h) break;
        size_t pos = (size_t)(h - buf);
        if (pos >= 1 && pos - 1 + 16 <= len) {
            const uint8_t *w = buf + pos - 1;
            uint32_t w0 = read_le32(w);
            uint32_t w2 = read_le32(w + 8);
            uint32_t w3 = read_le32(w + 12);
            if (w0 >= 0x52824340u && w0 <= 0x5282435fu &&
                w[7] == 0x6b &&
                w[11] == 0x54 && w[10] == 0x00 && (w2 & 0xfu) == 1u &&
                w[15] == 0xb5 && w[14] == 0x00 && (w3 & 0x1fu) == 0u) {
                uint32_t imm2 = (w2 & 0x00ffffffu) >> 5;
                uint32_t imm3 = (w3 & 0x00ffffffu) >> 5;
                if (imm2 == imm3 + 1 && imm2 > 0) {
                    hit_off = pos - 1 + 8;
                    fb_exp = w2;
                    fb_new = 0x14000000u + imm2;
                    cnt++;
                }
            }
        }
        p = h + 1;
        rem = len - (size_t)(p - buf);
    }
    if (cnt == 1) {
        *out_off = hit_off;
        *out_exp = fb_exp;
        *out_new = fb_new;
        return true;
    }
    return false;
}

static bool find_tbz_site(const uint8_t *buf, size_t len, const char *lbl,
                          const uint8_t *needle, size_t nlen, int delta,
                          int guard_off, const uint8_t *guard, size_t glen,
                          size_t *out_off, uint32_t *out_exp, uint32_t *out_new) {
    const uint8_t *p = buf;
    size_t rem = len;
    int cnt = 0;
    size_t f_off = 0;
    uint32_t f_exp = 0, f_new = 0;
    while (rem >= nlen) {
        const uint8_t *h = memmem(p, rem, needle, nlen);
        if (!h) break;
        ssize_t poff = (ssize_t)(h - buf) + delta;
        if (poff >= 0 && (size_t)poff + 4 <= len) {
            bool gok = true;
            if (guard && glen > 0) {
                ssize_t goff = poff + guard_off;
                if (goff < 0 || (size_t)goff + glen > len || memcmp(buf + goff, guard, glen) != 0)
                    gok = false;
            }
            if (gok) {
                uint32_t w = read_le32(buf + poff);
                if (w >= 0x36000000u && w <= 0x3607ffe0u && (w & 0x1fu) == 0u) {
                    uint32_t imm = (w - 0x36000000u) >> 5;
                    if (imm > 0 && imm < 16384u) {
                        f_off = (size_t)poff;
                        f_exp = w;
                        f_new = 0x14000000u + imm;
                        cnt++;
                    }
                }
            }
        }
        p = h + 1;
        rem = len - (size_t)(p - buf);
    }
    if (cnt == 1) {
        *out_off = f_off;
        *out_exp = f_exp;
        *out_new = f_new;
        return true;
    }
    log_msg("WARNING: %s signature count=%d (expected 1)", lbl, cnt);
    return false;
}

static bool find_source_opus_site(const uint8_t *buf, size_t len, size_t *out_off, uint32_t *out_exp) {
    static const uint8_t pat[8] = { 0x2a,0x1d,0x40,0xb9,0x5f,0x01,0x16,0x6b };
    static const uint8_t post[8] = { 0xe8,0x53,0x40,0xb9,0x08,0x00,0x08,0x0a };
    const uint8_t *p = buf;
    size_t rem = len;
    int cnt = 0;
    size_t f_off = 0;
    uint32_t f_exp = 0;
    while (rem >= sizeof(pat)) {
        const uint8_t *h = memmem(p, rem, pat, sizeof(pat));
        if (!h) break;
        size_t pos = (size_t)(h - buf);
        if (pos + 72 <= len) {
            const uint8_t *pre = buf + pos + 52;
            uint8_t b3 = buf[pos + 63];
            if (pre[0] == 0xdf && pre[1] == 0x1a && pre[2] == 0x00 && pre[3] == 0x71 &&
                pre[4] == 0x61 && pre[6] == 0x00 && pre[7] == 0x54 &&
                (b3 >= 0x94 && b3 <= 0x97) &&
                memcmp(buf + pos + 64, post, 8) == 0) {
                f_off = pos + 60;
                f_exp = read_le32(buf + f_off);
                cnt++;
            }
        }
        p = h + 1;
        rem = len - (size_t)(p - buf);
    }
    if (cnt == 1) {
        *out_off = f_off;
        *out_exp = f_exp;
        return true;
    }
    log_msg("WARNING: source_opus signature count=%d (expected 1)", cnt);
    return false;
}

static bool parse_meta_val(const char *txt, const char *key, char *out, size_t out_sz) {
    size_t klen = strlen(key);
    const char *p = txt;
    while (p && *p) {
        if (!strncmp(p, key, klen) && p[klen] == '=') {
            const char *v = p + klen + 1;
            const char *e = strchr(v, '\n');
            size_t vl = e ? (size_t)(e - v) : strlen(v);
            while (vl > 0 && (v[vl - 1] == '\r' || v[vl - 1] == ' ')) vl--;
            if (vl >= out_sz) vl = out_sz - 1;
            memcpy(out, v, vl);
            out[vl] = '\0';
            return true;
        }
        const char *nl = strchr(p, '\n');
        p = nl ? nl + 1 : NULL;
    }
    return false;
}

static bool check_cached_meta(const char *meta_path, const char *bin_path, const char *ver_key, const char *ver_val,
                              const char *orig_key, const char *orig_sha, const char *patch_key,
                              bool check_opus, const char *want_opus) {
    if (!file_exists(bin_path) || !file_exists(meta_path)) return false;
    char *meta = read_file_alloc(meta_path, 4096, NULL);
    if (!meta) return false;
    char v[32] = "", o[128] = "", p[128] = "", op[16] = "0";
    bool ok = parse_meta_val(meta, ver_key, v, sizeof(v)) &&
              parse_meta_val(meta, orig_key, o, sizeof(o)) &&
              parse_meta_val(meta, patch_key, p, sizeof(p));
    if (check_opus) parse_meta_val(meta, "_m_opus", op, sizeof(op));
    free(meta);
    if (!ok || strcmp(v, ver_val) != 0 || strcmp(o, orig_sha) != 0 || !p[0]) return false;
    if (check_opus && strcmp(op, want_opus) != 0) return false;
    char cur_sha[65];
    if (!sha256_file_hex(bin_path, cur_sha) || strcmp(cur_sha, p) != 0) return false;
    chown(bin_path, 0, 0);
    chmod(bin_path, 0644);
    set_selinux_ctx(bin_path, SELINUX_LIB_CTX);
    return true;
}

static bool write_patched_atomic(const char *dst, const uint8_t *buf, size_t len, char out_sha[65]) {
    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s.tmp", dst);
    int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (fd < 0) return false;
    size_t off = 0;
    while (off < len) {
        ssize_t w = write(fd, buf + off, len - off);
        if (w < 0) {
            if (errno == EINTR) continue;
            close(fd); unlink(tmp); return false;
        }
        off += (size_t)w;
    }
    fchown(fd, 0, 0);
    fchmod(fd, 0644);
    close(fd);
    set_selinux_ctx(tmp, SELINUX_LIB_CTX);
    if (rename(tmp, dst) != 0) { unlink(tmp); return false; }
    set_selinux_ctx(dst, SELINUX_LIB_CTX);
    sha256_hex(buf, len, out_sha);
    return true;
}

/* Returns: 0 = prepared/cached, 1 = error, 2 = not needed */
static int prepare_patched_bt_jni(int mode) {
    char stk[PATH_MAX];
    if (!find_stock_bt_jni(stk)) {
        log_msg("ERROR: stock libbluetooth_jni.so not found");
        return 1;
    }
    int fd = open(stk, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 1;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) { close(fd); return 1; }
    size_t sz = (size_t)st.st_size;
    uint8_t *orig = mmap(NULL, sz, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (orig == MAP_FAILED) return 1;

    char orig_sha[65];
    sha256_hex(orig, sz, orig_sha);

    if (mode == MODE_SOURCE) {
        if (!ENABLE_SOURCE_OPUS) { munmap(orig, sz); return 2; }
        if (check_cached_meta(PATCHED_SRC_META, PATCHED_SRC_JNI, "_s_ver", "1", "_s_orig", orig_sha, "_s_patch", false, NULL)) {
            munmap(orig, sz);
            return 0;
        }
        size_t o_off = 0; uint32_t o_exp = 0;
        if (!find_source_opus_site(orig, sz, &o_off, &o_exp)) { munmap(orig, sz); return 2; }
        uint8_t *work = malloc(sz);
        if (!work) { munmap(orig, sz); return 1; }
        memcpy(work, orig, sz);
        munmap(orig, sz);
        if (!patch_u32_mem(work, sz, o_off, o_exp, 0x52800020u, "source_opus")) { free(work); return 1; }
        char psha[65];
        bool ok = write_patched_atomic(PATCHED_SRC_JNI, work, sz, psha);
        free(work);
        if (!ok) return 1;
        char meta[512];
        snprintf(meta, sizeof(meta), "_s_ver=1\n_s_orig=%s\n_s_patch=%s\n_s_off=%zu\n_s_orig4=%08x\n",
                 orig_sha, psha, o_off, o_exp);
        write_text_file(PATCHED_SRC_META, meta, 0644);
        log_msg("Prepared source-opus libbluetooth_jni.so s1 (opus_off=%zu)", o_off);
        return 0;
    }

    static const char needle_guard[] = "return as codec_config is null";
    if (!memmem(orig, sz, needle_guard, sizeof(needle_guard) - 1)) {
        munmap(orig, sz);
        return 2;
    }

    const char *want_opus = ENABLE_SOURCE_OPUS ? "1" : "0";
    if (check_cached_meta(PATCHED_META, PATCHED_JNI, "_m_ver", "5", "_m_orig", orig_sha, "_m_patch", true, want_opus)) {
        munmap(orig, sz);
        return 0;
    }

    size_t c_off = 0; uint32_t c_exp = 0, c_new = 0;
    if (!find_codec_guard(orig, sz, &c_off, &c_exp, &c_new)) {
        log_msg("ERROR: unique bta_av_ssm_execute guard signature not found in %s", stk);
        munmap(orig, sz);
        return 1;
    }

    uint8_t *work = malloc(sz);
    if (!work) { munmap(orig, sz); return 1; }
    memcpy(work, orig, sz);

    if (!patch_u32_mem(work, sz, c_off, c_exp, c_new, "codec_guard")) {
        free(work); munmap(orig, sz); return 1;
    }

    /* AVRCP concurrent patches (4/4) */
    int avrcp_n = 0;
    size_t off = 0; uint32_t exp = 0, nw = 0;
    static const uint8_t s2_n[] = { 0x89,0x32,0x69,0x79,0x3f,0x01,0x08,0x6b }, s2_g[] = { 0x41,0x25,0x00,0x54 };
    static const uint8_t s3_n[] = { 0x18,0x51,0x44,0xf9,0x58,0x55 },           s3_g[] = { 0xa0,0x42,0x00,0x91 };
    static const uint8_t s4_n[] = { 0x19,0x51,0x44,0xf9,0xf9,0x19 },           s4_g[] = { 0xe0,0x03,0x15,0xaa };
    static const uint8_t s6_n[] = { 0x28,0x17,0x40,0xf9,0xf4,0x03,0x01,0xaa,0xa8,0x83,0x1e,0xf8 }, s6_g[] = { 0x88,0x0e,0x40,0x39 };
    if (find_tbz_site(orig, sz, "avrcp_s2", s2_n, sizeof(s2_n), -4, 12, s2_g, sizeof(s2_g), &off, &exp, &nw) &&
        patch_u32_mem(work, sz, off, exp, nw, "avrcp_s2")) avrcp_n++;
    if (find_tbz_site(orig, sz, "avrcp_s3", s3_n, sizeof(s3_n), -20, 4, s3_g, sizeof(s3_g), &off, &exp, &nw) &&
        patch_u32_mem(work, sz, off, exp, nw, "avrcp_s3")) avrcp_n++;
    if (find_tbz_site(orig, sz, "avrcp_s4", s4_n, sizeof(s4_n), -20, 4, s4_g, sizeof(s4_g), &off, &exp, &nw) &&
        patch_u32_mem(work, sz, off, exp, nw, "avrcp_s4")) avrcp_n++;
    if (find_tbz_site(orig, sz, "avrcp_s6", s6_n, sizeof(s6_n), 32, 4, s6_g, sizeof(s6_g), &off, &exp, &nw) &&
        patch_u32_mem(work, sz, off, exp, nw, "avrcp_s6")) avrcp_n++;
    log_msg("Applied %d/4 AVRCP Concurrent Mode patches", avrcp_n);

    /* Concurrent volume patches (2/2) */
    int vol_n = 0;
    {
        static const uint8_t cat2_n[] = { 0x08,0xc1,0x1d,0x91,0x89,0xc2,0x41,0x79 };
        const uint8_t *p = orig; size_t rem = sz; int cnt = 0; size_t hit = 0;
        while (rem >= sizeof(cat2_n)) {
            const uint8_t *h = memmem(p, rem, cat2_n, sizeof(cat2_n));
            if (!h) break;
            size_t pos = (size_t)(h - orig);
            if (pos >= 8 && read_le32(orig + pos - 8) == 0x370002c0u) { hit = pos - 8; cnt++; }
            p = h + 1; rem = sz - (size_t)(p - orig);
        }
        if (cnt == 1) {
            if (!patch_u32_mem(work, sz, hit, 0x370002c0u, 0x14000016u, "avrcp_cat2")) { free(work); munmap(orig, sz); return 1; }
            vol_n++;
        }
    }
    {
        static const uint8_t sdp_n[] = { 0x68,0x21,0x82,0x52,0x9f,0x6e,0x00,0xf9,0xdf,0x02,0x08,0x6b };
        const uint8_t *p = orig; size_t rem = sz; int cnt = 0; size_t hit = 0;
        while (rem >= sizeof(sdp_n)) {
            const uint8_t *h = memmem(p, rem, sdp_n, sizeof(sdp_n));
            if (!h) break;
            hit = (size_t)(h - orig) + 4; cnt++;
            p = h + 1; rem = sz - (size_t)(p - orig);
        }
        if (cnt == 1) {
            if (!patch_u32_mem(work, sz, hit, 0xf9006e9fu, 0xd503201fu, "avrcp_sdp_keep")) { free(work); munmap(orig, sz); return 1; }
            vol_n++;
        }
    }

    /* Sink active kEmpty guard (8/8 instructions) */
    int kempty_ok = 0;
    {
        static const uint8_t ke_n[] = { 0x70,0x15,0xfa,0x97,0x35,0xe0,0x9f,0x52 };
        const uint8_t *p = orig; size_t rem = sz; int cnt = 0; size_t hit = 0;
        while (rem >= sizeof(ke_n)) {
            const uint8_t *h = memmem(p, rem, ke_n, sizeof(ke_n));
            if (!h) break;
            size_t pos = (size_t)(h - orig);
            if (pos >= 20 && pos + 16 <= sz &&
                read_le32(orig + pos - 20) == 0xaa1403e0u &&
                read_le32(orig + pos + 12) == 0x7104051fu) {
                hit = pos; cnt++;
            }
            p = h + 1; rem = sz - (size_t)(p - orig);
        }
        if (cnt == 1) {
            static const struct { size_t d; uint32_t e; uint32_t n; const char *l; } ks[8] = {
                { 16, 0x54000481u, 0x540000e1u, "kempty_b1" },
                { 40, 0x540003c1u, 0x54000021u, "kempty_b2" },
                { 44, 0x90ffcb40u, 0xb9400269u, "kempty_ldr" },
                { 48, 0x913c5800u, 0x79400a6au, "kempty_ldrh" },
                { 52, 0x97fa1563u, 0x2a0a0129u, "kempty_orr" },
                { 56, 0x0a150008u, 0x34fffda9u, "kempty_cbz" },
                { 60, 0x7104051fu, 0x54000321u, "kempty_bne" },
                { 64, 0x540006a1u, 0x14000007u, "kempty_skip" },
            };
            bool ok8 = true;
            for (int i = 0; i < 8; ++i) {
                if (!patch_u32_mem(work, sz, hit + ks[i].d, ks[i].e, ks[i].n, ks[i].l)) { ok8 = false; break; }
            }
            if (ok8) {
                kempty_ok = 1;
                log_msg("Applied 8/8 set_active_peer_int kEmpty guard instructions");
            } else {
                free(work); munmap(orig, sz); return 1;
            }
        } else {
            log_msg("WARNING: sink_kempty signature count=%d (expected 1)", cnt);
        }
    }

    int opus_ok = 0;
    if (ENABLE_SOURCE_OPUS) {
        size_t o_off = 0; uint32_t o_exp = 0;
        if (find_source_opus_site(orig, sz, &o_off, &o_exp) &&
            patch_u32_mem(work, sz, o_off, o_exp, 0x52800020u, "source_opus")) {
            opus_ok = 1;
        }
    }
    munmap(orig, sz);

    char psha[65];
    bool wrote = write_patched_atomic(PATCHED_JNI, work, sz, psha);
    free(work);
    if (!wrote) return 1;

    char meta[512];
    snprintf(meta, sizeof(meta), "_m_ver=5\n_m_orig=%s\n_m_patch=%s\n_m_avrcp=%d\n_m_vol=%d\n_m_kempty=%d\n_m_opus=%d\n",
             orig_sha, psha, avrcp_n, vol_n, kempty_ok, opus_ok);
    write_text_file(PATCHED_META, meta, 0644);
    log_msg("Prepared patched libbluetooth_jni.so v5 (codec_off=%zu avrcp=%d/4 vol=%d/2 kempty=%d/1 opus=%d/1)",
            c_off, avrcp_n, vol_n, kempty_ok, opus_ok);
    return 0;
}

static const char *target_patched_jni(int mode) {
    if (mode == MODE_SOURCE && ENABLE_SOURCE_OPUS) return PATCHED_SRC_JNI;
    return PATCHED_JNI;
}

static const char *path_basename(const char *p) {
    const char *s = strrchr(p, '/');
    return s ? s + 1 : p;
}

static bool native_needs_patch(int mode) {
    if (mode == MODE_SOURCE) {
        if (!ENABLE_SOURCE_OPUS) return false;
        if (file_exists(PATCHED_SRC_JNI)) return true;
        char stk[PATH_MAX];
        if (!find_stock_bt_jni(stk)) return false;
        int fd = open(stk, O_RDONLY | O_CLOEXEC);
        if (fd < 0) return false;
        struct stat st;
        if (fstat(fd, &st) != 0 || st.st_size <= 0) { close(fd); return false; }
        uint8_t *m = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
        close(fd);
        if (m == MAP_FAILED) return false;
        size_t o = 0; uint32_t e = 0;
        bool ok = find_source_opus_site(m, (size_t)st.st_size, &o, &e);
        munmap(m, (size_t)st.st_size);
        return ok;
    }
    if (file_exists(PATCHED_JNI)) return true;
    char stk[PATH_MAX];
    if (!find_stock_bt_jni(stk)) return false;
    int fd = open(stk, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) { close(fd); return false; }
    uint8_t *m = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (m == MAP_FAILED) return false;
    static const char needle[] = "return as codec_config is null";
    bool ok = memmem(m, (size_t)st.st_size, needle, sizeof(needle) - 1) != NULL;
    munmap(m, (size_t)st.st_size);
    return ok;
}

/* Forked setns(2) + mount(2)/umount2(2) so parent mount namespace never changes. */
static bool mount_in_pid_ns(const char *pid_str, const char *src, bool do_mount) {
    char pdir[64];
    snprintf(pdir, sizeof(pdir), "/proc/%s", pid_str);
    if (!dir_exists(pdir)) return true;
    const char *base = src ? path_basename(src) : NULL;
    if (do_mount && ns_has_mount(pid_str, BT_JNI, base)) return true;
    if (!do_mount && !ns_has_mount(pid_str, BT_JNI, NULL)) return true;

    pid_t pid = fork();
    if (pid < 0) return false;
    if (pid == 0) {
        if (strcmp(pid_str, "self") != 0) {
            char nspath[64];
            snprintf(nspath, sizeof(nspath), "/proc/%s/ns/mnt", pid_str);
            int nsfd = open(nspath, O_RDONLY | O_CLOEXEC);
            if (nsfd < 0 || setns(nsfd, CLONE_NEWNS) != 0) {
                if (nsfd >= 0) close(nsfd);
                _exit(1);
            }
            close(nsfd);
        }
        if (do_mount) {
            if (ns_has_mount("self", BT_JNI, NULL)) {
                umount2(BT_JNI, MNT_DETACH);
            }
            if (mount(src, BT_JNI, NULL, MS_BIND, NULL) != 0) _exit(2);
        } else {
            if (umount(BT_JNI) != 0 && umount2(BT_JNI, MNT_DETACH) != 0) _exit(3);
        }
        _exit(0);
    }
    int st = 0;
    while (waitpid(pid, &st, 0) < 0 && errno == EINTR) {}
    return WIFEXITED(st) && WEXITSTATUS(st) == 0;
}

static void umount_native_bt_patch(void) {
    mount_in_pid_ns("1", NULL, false);
    pid_t zpids[16];
    int nz = find_pids_by_argv0("zygote64", zpids, 8);
    nz += find_pids_by_argv0("zygote", zpids + nz, 8);
    for (int i = 0; i < nz; ++i) {
        char ps[32];
        snprintf(ps, sizeof(ps), "%d", (int)zpids[i]);
        mount_in_pid_ns(ps, NULL, false);
    }
    if (ns_has_mount("self", BT_JNI, NULL)) {
        if (umount(BT_JNI) != 0) umount2(BT_JNI, MNT_DETACH);
    }
}

static bool ensure_native_bt_patch(int mode) {
    if (mode == MODE_SOURCE && !ENABLE_SOURCE_OPUS) {
        umount_native_bt_patch();
        return true;
    }
    if (!file_exists(BT_JNI)) return false;
    int rc = prepare_patched_bt_jni(mode);
    if (rc == 2) return true;
    if (rc != 0) return false;
    const char *tjni = target_patched_jni(mode);
    const char *base = path_basename(tjni);

    pid_t zpids[16];
    int nz = find_pids_by_argv0("zygote64", zpids, 8);
    nz += find_pids_by_argv0("zygote", zpids + nz, 8);

    /* Fast path: if already mounted everywhere with matching patched binary, skip unmount/remount entirely! */
    bool all_ok = ns_has_mount("1", BT_JNI, base) && ns_has_mount("self", BT_JNI, base);
    for (int i = 0; all_ok && i < nz; ++i) {
        char ps[32];
        snprintf(ps, sizeof(ps), "%d", (int)zpids[i]);
        if (!ns_has_mount(ps, BT_JNI, base)) all_ok = false;
    }
    if (all_ok) {
        log_msg("native patch already mounted for %s (skipped remount)", mode_name(mode));
        return true;
    }

    if (!mount_in_pid_ns("1", tjni, true)) {
        log_msg("ERROR: bind-mount in pid 1 failed");
        return false;
    }
    for (int i = 0; i < nz; ++i) {
        char ps[32];
        snprintf(ps, sizeof(ps), "%d", (int)zpids[i]);
        if (!mount_in_pid_ns(ps, tjni, true)) {
            log_msg("ERROR: bind-mount in zygote %s failed", ps);
            return false;
        }
    }
    if (!ns_has_mount("self", BT_JNI, base)) {
        if (ns_has_mount("self", BT_JNI, NULL)) {
            if (umount(BT_JNI) != 0) umount2(BT_JNI, MNT_DETACH);
        }
        mount(tjni, BT_JNI, NULL, MS_BIND, NULL);
    }
    log_msg("bind-mounted %s for %s", base, mode_name(mode));
    return true;
}

static bool bt_uses_patched_jni(int mode) {
    if (!native_needs_patch(mode)) return true;
    const char *tjni = target_patched_jni(mode);
    struct stat st;
    if (stat(tjni, &st) != 0) return false;
    unsigned long long target_ino = (unsigned long long)st.st_ino;

    pid_t bpids[4];
    if (find_pids_by_argv0("com.android.bluetooth", bpids, 4) <= 0) return false;
    char mpath[64];
    snprintf(mpath, sizeof(mpath), "/proc/%d/maps", (int)bpids[0]);
    FILE *fp = fopen(mpath, "re");
    if (!fp) return false;
    char line[2048];
    bool ok = false;
    while (fgets(line, sizeof(line), fp)) {
        unsigned long long ino = 0;
        char pathname[PATH_MAX] = "";
        if (sscanf(line, "%*x-%*x %*s %*x %*x:%*x %llu %4095s", &ino, pathname) == 2) {
            if (ino == target_ino && !strcmp(pathname, BT_JNI)) { ok = true; break; }
        }
    }
    fclose(fp);
    return ok;
}

/* ---- Role properties ---- */

static void apply_opus_props(int mode) {
    if (ENABLE_SOURCE_OPUS) {
        prop_set("persist.bluetooth.opus.enabled", "true");
        prop_set("bluetooth.a2dp.source.aac_priority.config", "1201");
        prop_set("persist.bluetooth.disable.mihc", mode == MODE_CONCURRENT ? "true" : "false");
        return;
    }
    prop_del("bluetooth.a2dp.source.aac_priority.config");
    if (mode == MODE_SOURCE) {
        prop_set("persist.bluetooth.opus.enabled", "false");
        prop_set("persist.bluetooth.disable.mihc", "false");
    } else if (mode == MODE_CONCURRENT) {
        prop_set("persist.bluetooth.opus.enabled", "true");
        prop_set("persist.bluetooth.disable.mihc", "true");
    } else {
        prop_set("persist.bluetooth.opus.enabled", "true");
        prop_set("persist.bluetooth.disable.mihc", "false");
    }
}

static void apply_avrcp_props(const char *tgt, const char *ctrl) {
    prop_set("bluetooth.profile.avrcp.target.enabled", tgt);
    prop_set("bluetooth.profile.avrcp.controller.enabled", ctrl);
    prop_set("persist.bluetooth.avrcp.target.enabled", tgt);
    prop_set("persist.bluetooth.avrcp.controller.enabled", ctrl);
}

static bool apply_mode_props(int mode, bool with_overlay) {
    if (!find_resetprop()) {
        log_msg("ERROR: resetprop not found");
        return false;
    }
    const char *src_v = (mode == MODE_SINK) ? "false" : "true";
    const char *sink_v = (mode == MODE_SOURCE) ? "false" : "true";
    const char *atgt = (mode == MODE_SINK) ? "false" : "true";
    const char *actrl = (mode == MODE_SOURCE) ? "false" : "true";

    prop_set("bluetooth.profile.a2dp.source.enabled", src_v);
    prop_set("bluetooth.profile.a2dp.sink.enabled", sink_v);
    prop_set("persist.bluetooth.a2dp.source.enabled", src_v);
    prop_set("persist.bluetooth.a2dp.sink.enabled", sink_v);
    /* HyperOS 4 yunluo ships bap.unicast.client.enabled=true without initializing
     * LeAudioClient, causing bta_ag_sco_open -> LeAudioClient::Get() SIGABRT on mic/SCO open. */
    prop_set("bluetooth.profile.bap.unicast.client.enabled", "false");
    apply_avrcp_props(atgt, actrl);
    apply_opus_props(mode);

    if (with_overlay) {
        if (mode == MODE_SOURCE) disable_audio_focus_overlay();
        else ensure_audio_focus_overlay();
    }

    char gs[16], gk[16], gc[16], gt[16], gb[16];
    prop_get("bluetooth.profile.a2dp.source.enabled", gs, sizeof(gs));
    prop_get("bluetooth.profile.a2dp.sink.enabled", gk, sizeof(gk));
    prop_get("bluetooth.profile.avrcp.controller.enabled", gc, sizeof(gc));
    prop_get("bluetooth.profile.avrcp.target.enabled", gt, sizeof(gt));
    prop_get("bluetooth.profile.bap.unicast.client.enabled", gb, sizeof(gb));
    log_msg("mode=%s src=%s sink=%s avrcpc=%s avrcpt=%s bap=%s", mode_name(mode), gs, gk, gc, gt, gb);
    return !strcmp(gs, src_v) && !strcmp(gk, sink_v);
}

/* ---- Single cached dumpsys bluetooth_manager parser ---- */

typedef struct {
    bool bt_on;
    bool sink_enabled;
    bool sink_disabled;
    bool src_enabled;
    bool src_disabled;
} bt_snap_t;

static void parse_bt_dumpsys_flags(const char *dump, bt_snap_t *s) {
    memset(s, 0, sizeof(*s));
    if (strcasestr(dump, "A2DP Sink State: Enabled")) s->sink_enabled = true;
    if (strcasestr(dump, "A2DP Sink State: Disabled")) s->sink_disabled = true;
    if (strcasestr(dump, "A2DP Source State: Enabled")) s->src_enabled = true;
    if (strcasestr(dump, "A2DP Source State: Disabled")) s->src_disabled = true;

    const char *p = dump;
    while (p && *p) {
        const char *nl = strchr(p, '\n');
        size_t len = nl ? (size_t)(nl - p) : strlen(p);
        while (len > 0 && p[len - 1] == '\r') len--;
        const char *q = p;
        size_t ql = len;
        while (ql > 0 && (*q == ' ' || *q == '\t')) { q++; ql--; }
        if (ql >= 6 && !strncasecmp(q, "State:", 6)) {
            const char *v = q + 6;
            size_t vl = ql - 6;
            while (vl > 0 && (*v == ' ' || *v == '\t')) { v++; vl--; }
            if (vl >= 2 && !strncasecmp(v, "ON", 2) && (vl == 2 || isspace((unsigned char)v[2]))) {
                s->bt_on = true;
                break;
            }
        }
        p = nl ? nl + 1 : NULL;
    }
}

static bool snap_states_ok(const bt_snap_t *s, int mode) {
    if (mode == MODE_SINK) return s->sink_enabled && s->src_disabled;
    if (mode == MODE_SOURCE) return s->src_enabled && s->sink_disabled;
    return s->sink_enabled && s->src_enabled;
}

static bool poll_bt_snapshot(bt_snap_t *s) {
    static const size_t CAP = 524288;
    char *buf = malloc(CAP);
    if (!buf) return false;
    char *av[] = { ANDROID_DUMPSYS, "bluetooth_manager", NULL };
    int rc = run_exec_capture(av, buf, CAP, 4000, false);
    parse_bt_dumpsys_flags(buf, s);
    free(buf);
    return rc == 0;
}

static bool bt_state_is_on(void) {
    bt_snap_t s;
    poll_bt_snapshot(&s);
    return s.bt_on;
}

static bool bt_service_cmd(const char *action) {
    char out[1024];
    char *av[] = { ANDROID_CMD, "bluetooth_manager", (char *)action, NULL };
    run_exec_capture(av, out, sizeof(out), 5000, true);
    if (strcasestr(out, "Success") || strcasestr(out, "enabled") || strcasestr(out, "disabled"))
        return true;
    char *av2[] = { ANDROID_SVC, "bluetooth", (char *)action, NULL };
    run_exec_capture(av2, out, sizeof(out), 5000, true);
    return strcasestr(out, "Success") != NULL;
}

static void force_stop_bluetooth(void) {
    pid_t pids[8];
    int n_bt = find_pids_by_argv0("com.android.bluetooth", pids, 8);
    if (n_bt > 0) {
        char *a1[] = { ANDROID_AM, "force-stop", "com.android.bluetooth", NULL };
        run_exec_capture(a1, NULL, 0, 3000, true);
        n_bt = find_pids_by_argv0("com.android.bluetooth", pids, 8);
        for (int i = 0; i < n_bt; ++i) kill(pids[i], SIGKILL);
    }
    int n_xm = find_pids_by_argv0("com.xiaomi.bluetooth", pids, 8);
    if (n_xm > 0) {
        char *a2[] = { ANDROID_AM, "force-stop", "com.xiaomi.bluetooth", NULL };
        run_exec_capture(a2, NULL, 0, 3000, true);
        n_xm = find_pids_by_argv0("com.xiaomi.bluetooth", pids, 8);
        for (int i = 0; i < n_xm; ++i) kill(pids[i], SIGKILL);
    }
}

/* ---- A2dpHelperMain daemon management ---- */

static bool find_helper_dex_src(char out[PATH_MAX]) {
    char c1[PATH_MAX], c2[PATH_MAX];
    snprintf(c1, sizeof(c1), "%s/bin/A2dpSinkHelper.dex", g_moddir);
    snprintf(c2, sizeof(c2), "%s/A2dpSinkHelper.dex", g_moddir);
    const char *cands[] = {
        c1,
        "/data/adb/modules/yunluo_hyperos_fixes/bin/A2dpSinkHelper.dex",
        c2,
        "/data/adb/modules/a2dp_sink_yunluo/A2dpSinkHelper.dex",
        NULL
    };
    for (int i = 0; cands[i]; ++i) {
        if (file_exists(cands[i])) {
            snprintf(out, PATH_MAX, "%s", cands[i]);
            return true;
        }
    }
    return false;
}

static bool ensure_helper_dex(void) {
    char src[PATH_MAX];
    if (!find_helper_dex_src(src)) {
        log_msg("ERROR: A2dpSinkHelper.dex not found");
        return false;
    }
    if (!file_exists(HELPER_DEX_TMP) || !files_equal(src, HELPER_DEX_TMP)) {
        if (!copy_file_atomic(src, HELPER_DEX_TMP, 2000, 2000, 0644, SELINUX_SHELL_DATA_CTX))
            return false;
    } else {
        chown(HELPER_DEX_TMP, 2000, 2000);
        chmod(HELPER_DEX_TMP, 0644);
        set_selinux_ctx(HELPER_DEX_TMP, SELINUX_SHELL_DATA_CTX);
    }
    return true;
}

static void write_tmp_flag(const char *path) {
    touch_file(path, 0644);
    chown(path, 2000, 2000);
    chmod(path, 0644);
    set_selinux_ctx(path, SELINUX_SHELL_DATA_CTX);
}

static void ensure_helper_wake_fifo(void) {
    struct stat st;
    if (lstat(HELPER_WAKE_FIFO, &st) == 0) {
        if (!S_ISFIFO(st.st_mode)) unlink(HELPER_WAKE_FIFO);
    }
    if (lstat(HELPER_WAKE_FIFO, &st) != 0) {
        (void)mkfifo(HELPER_WAKE_FIFO, 0644);
    }
    chown(HELPER_WAKE_FIFO, 2000, 2000);
    chmod(HELPER_WAKE_FIFO, 0644);
    set_selinux_ctx(HELPER_WAKE_FIFO, SELINUX_SHELL_DATA_CTX);
}

static void wake_helper_daemon(void) {
    int fd = open(HELPER_WAKE_FIFO, O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd >= 0) {
        char b = 'W';
        (void)write(fd, &b, 1);
        close(fd);
    }
}

static void sync_helper_flags(void) {
    int m = current_mode();
    unlink(HELPER_SINK_FLAG);
    unlink(HELPER_CONCURRENT_FLAG);
    unlink(HELPER_SOURCE_FLAG);
    unlink(HELPER_AUTOPAIR_FLAG);
    if (m == MODE_SINK) {
        write_tmp_flag(HELPER_SINK_FLAG);
        if (autopair_enabled()) write_tmp_flag(HELPER_AUTOPAIR_FLAG);
    } else if (m == MODE_CONCURRENT) {
        write_tmp_flag(HELPER_CONCURRENT_FLAG);
        if (autopair_enabled()) write_tmp_flag(HELPER_AUTOPAIR_FLAG);
    } else {
        write_tmp_flag(HELPER_SOURCE_FLAG);
    }
    wake_helper_daemon();
}

static bool helper_dex_needs_restart(void) {
    char src[PATH_MAX];
    return find_helper_dex_src(src) && file_exists(HELPER_DEX_TMP) && !files_equal(src, HELPER_DEX_TMP);
}

static void pause_helper_daemon(void) {
    unlink(HELPER_SINK_FLAG);
    unlink(HELPER_CONCURRENT_FLAG);
    unlink(HELPER_SOURCE_FLAG);
    unlink(HELPER_AUTOPAIR_FLAG);
    unlink(HELPER_CONNECTED_FILE);
    g_restore_flags_on_exit = true;
}

static void stop_helper_daemon(void) {
    unlink(HELPER_SINK_FLAG);
    unlink(HELPER_CONCURRENT_FLAG);
    unlink(HELPER_SOURCE_FLAG);
    unlink(HELPER_AUTOPAIR_FLAG);
    unlink(HELPER_CONNECTED_FILE);
    g_restore_flags_on_exit = false;
    kill_helper_tree();
    /* Latency cut: no redundant pre-disable `run_helper scanmode get/21` JVMs. */
}

static void move_self_to_root_cgroups(void) {
    static const char *const cgs[] = {
        "/sys/fs/cgroup/cgroup.procs",
        "/dev/memcg/cgroup.procs",
        "/dev/cpuset/cgroup.procs",
        "/dev/cpuctl/cgroup.procs",
        "/dev/blkio/cgroup.procs",
        "/dev/stune/cgroup.procs",
        "/sys/fs/cgroup/memory/cgroup.procs",
        "/sys/fs/cgroup/freezer/cgroup.procs",
        NULL
    };
    char pidbuf[32];
    int n = snprintf(pidbuf, sizeof(pidbuf), "%d\n", (int)getpid());
    for (int i = 0; cgs[i]; ++i) {
        int fd = open(cgs[i], O_WRONLY | O_CLOEXEC);
        if (fd >= 0) { (void)write(fd, pidbuf, (size_t)n); close(fd); }
    }
}

static bool start_helper_daemon(bool force_restart) {
    char src[PATH_MAX];
    if (find_helper_dex_src(src) && file_exists(HELPER_DEX_TMP) && !files_equal(src, HELPER_DEX_TMP)) {
        force_restart = true;
    }
    sync_helper_flags();
    ensure_helper_wake_fifo();
    if (!ensure_helper_dex()) return false;
    if (!force_restart && find_helper_daemon_pid() > 1) return true;

    if (find_resetprop()) {
        static const char *const tags[] = {
            "log.tag.A2dpSinkStateMachine",
            "log.tag.A2dpSinkStreamHandler",
            "log.tag.AvrcpControllerStateMachine",
            "log.tag.A2dpStateMachine",
            "log.tag.HeadsetStateMachine",
            "log.tag.A2dpService",
            "log.tag.HeadsetService",
            "log.tag.A2dpSinkService",
            NULL
        };
        for (int i = 0; tags[i]; ++i) prop_set(tags[i], "D");
    }

    kill_helper_tree();
    trim_log_file(HELPER_LOG, 131072, 100);
    int hfd = open(HELPER_LOG, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0644);
    if (hfd >= 0) close(hfd);
    chown(HELPER_LOG, 0, 0);
    chmod(HELPER_LOG, 0644);
    set_selinux_ctx(HELPER_LOG, SELINUX_SHELL_DATA_CTX);

    /* Double-fork daemon so PPID=1 and no caller pipe FDs leak into app_process */
    int ready_p[2] = { -1, -1 };
    if (pipe2(ready_p, O_CLOEXEC) != 0) return false;
    pid_t p1 = fork();
    if (p1 < 0) { close(ready_p[0]); close(ready_p[1]); return false; }
    if (p1 == 0) {
        setsid();
        pid_t p2 = fork();
        if (p2 < 0) _exit(1);
        if (p2 > 0) {
            (void)write(ready_p[1], &p2, sizeof(p2));
            _exit(0);
        }
        close(ready_p[0]);
        close(ready_p[1]);

        int dn = open("/dev/null", O_RDONLY);
        if (dn >= 0) { dup2(dn, 0); if (dn > 2) close(dn); }
        int lf = open(HELPER_LOG, O_WRONLY | O_CREAT | O_APPEND, 0644);
        if (lf >= 0) { dup2(lf, 1); dup2(lf, 2); if (lf > 2) close(lf); }
        long maxfd = sysconf(_SC_OPEN_MAX);
        if (maxfd < 64 || maxfd > 1024) maxfd = 1024;
        for (int fd = 3; fd < (int)maxfd; ++fd) close(fd);

        move_self_to_root_cgroups();
        setenv("CLASSPATH", HELPER_DEX_TMP, 1);
        char *av[] = {
            ANDROID_APP_PROCESS, "/system/bin", "A2dpHelperMain", "daemon",
            HELPER_SINK_FLAG, HELPER_AUTOPAIR_FLAG, HELPER_CONCURRENT_FLAG, HELPER_SOURCE_FLAG,
            NULL
        };
        execv(ANDROID_APP_PROCESS, av);
        _exit(127);
    }
    close(ready_p[1]);
    pid_t dpid = -1;
    (void)read(ready_p[0], &dpid, sizeof(dpid));
    close(ready_p[0]);
    int st = 0;
    while (waitpid(p1, &st, 0) < 0 && errno == EINTR) {}

    for (int i = 0; i < 40; ++i) {
        pid_t hp = (dpid > 1 && kill(dpid, 0) == 0) ? dpid : find_helper_daemon_pid();
        if (hp > 1) {
            char ps[32];
            snprintf(ps, sizeof(ps), "%d\n", (int)hp);
            write_text_file(HELPER_PID, ps, 0644);
            log_msg("Started A2dpHelperMain daemon (pid=%d)", (int)hp);
            return true;
        }
        msleep(50);
    }
    log_msg("WARNING: A2dpHelperMain daemon PID not confirmed after launch");
    return false;
}

static bool set_autopair(const char *act) {
    int cm = current_mode();
    if (cm == MODE_SOURCE) {
        puts("Always discoverable is only available in Input or Dual mode.");
        return false;
    }
    bool enable;
    if (!act || !strcmp(act, "toggle")) enable = !autopair_enabled();
    else if (!strcmp(act, "on") || !strcmp(act, "enable") || !strcmp(act, "1") || !strcmp(act, "true")) enable = true;
    else if (!strcmp(act, "off") || !strcmp(act, "disable") || !strcmp(act, "0") || !strcmp(act, "false")) enable = false;
    else { puts("Usage: searchable|autopair [on|off|toggle]"); return false; }

    if (enable) {
        mkdir_p("/data/adb", 0700);
        touch_file(AUTOPAIR_MARKER, 0644);
        sync_helper_flags();
        start_helper_daemon(false);
        log_msg("Always discoverable enabled in %s mode", mode_name(cm));
        puts("Always discoverable: ON.");
    } else {
        unlink(AUTOPAIR_MARKER);
        sync_helper_flags();
        log_msg("Always discoverable disabled in %s mode", mode_name(cm));
        puts("Always discoverable: OFF.");
    }
    /* Apply scanmode immediately without extra JVM spawn if daemon is running; daemon enforces within <=500ms. */
    if (bt_state_is_on() && find_helper_daemon_pid() <= 1 && ensure_helper_dex()) {
        setenv("CLASSPATH", HELPER_DEX_TMP, 1);
        char *av[] = { ANDROID_APP_PROCESS, "/system/bin", "A2dpHelperMain", "scanmode", enable ? "23" : "21", NULL };
        run_exec_capture(av, NULL, 0, 4000, false);
    }
    return true;
}

/* ---- Fast Bluetooth restart orchestration ---- */

static bool restart_bluetooth(int mode, bool props_already_set, bool clear_busy_fast) {
    if (!find_resetprop()) {
        log_msg("ERROR: resetprop not found");
        return false;
    }
    uint64_t t0 = monotonic_ms();
    ensure_helper_wake_fifo();
    if (helper_dex_needs_restart() || find_helper_daemon_pid() <= 1) {
        stop_helper_daemon();
    } else {
        pause_helper_daemon();
    }

    for (int attempt = 1; attempt <= 3; ++attempt) {
        log_msg("restarting BT for %s (attempt %d)", mode_name(mode), attempt);
        if (attempt > 1 || !props_already_set) {
            apply_mode_props(mode, false);
        }
        bt_service_cmd("disable");

        /* Fast 50ms /proc poll for BT PID exit (up to 4s) */
        for (int i = 0; i < 80; ++i) {
            pid_t bp[4];
            if (find_pids_by_argv0("com.android.bluetooth", bp, 4) == 0) break;
            msleep(50);
        }

        force_stop_bluetooth();
        ensure_native_bt_patch(mode);
        if (attempt > 1) {
            apply_mode_props(mode, true);
        } else {
            /* Sequential overlay toggle avoids system_server contention with BT disable/exit. */
            if (mode == MODE_SOURCE) disable_audio_focus_overlay();
            else ensure_audio_focus_overlay();
        }
        if (clear_busy_fast) {
            int gs = (mode != MODE_SOURCE && autopair_enabled()) ? 1 : 0;
            put_global(GLOBAL_MODE_KEY, mode_name(mode));
            put_global(GLOBAL_SEARCHABLE_KEY, gs ? "1" : "0");
        }
        bt_service_cmd("enable");

        /* Single cached dumpsys per 100ms poll tick (up to 15s); no extra sleep 1 re-check */
        bt_snap_t last_s = { 0 };
        for (int i = 0; i < 150; ++i) {
            poll_bt_snapshot(&last_s);
            if (last_s.bt_on && snap_states_ok(&last_s, mode)) {
                log_msg("BT states OK for %s (%llums)",
                        mode_name(mode), (unsigned long long)(monotonic_ms() - t0));
                g_restore_flags_on_exit = false;
                sync_helper_flags();
                if (clear_busy_fast) {
                    g_busy_trap_active = false;
                    put_global(GLOBAL_BUSY_KEY, "0");
                }
                start_helper_daemon(false);
                return true;
            }
            msleep(100);
        }
        log_msg("WARNING: states not OK for %s after attempt %d (on=%d se=%d sd=%d ae=%d ad=%d)",
                mode_name(mode), attempt, last_s.bt_on, last_s.sink_enabled, last_s.sink_disabled,
                last_s.src_enabled, last_s.src_disabled);
    }

    log_msg("final corrective restart for %s", mode_name(mode));
    apply_mode_props(mode, true);
    bt_service_cmd("disable");
    msleep(2500);
    force_stop_bluetooth();
    msleep(500);
    ensure_native_bt_patch(mode);
    apply_mode_props(mode, true);
    bt_service_cmd("enable");

    for (int i = 0; i < 30; ++i) {
        bt_snap_t s;
        poll_bt_snapshot(&s);
        if (s.bt_on && snap_states_ok(&s, mode)) {
            log_msg("BT states OK for %s (final attempt, %llums)", mode_name(mode), (unsigned long long)(monotonic_ms() - t0));
            g_restore_flags_on_exit = false;
            sync_helper_flags();
            if (clear_busy_fast) {
                g_busy_trap_active = false;
                sync_global_state(0);
            }
            start_helper_daemon(false);
            return true;
        }
        msleep(500);
    }
    g_restore_flags_on_exit = false;
    sync_helper_flags();
    bt_snap_t final_s;
    poll_bt_snapshot(&final_s);
    return snap_states_ok(&final_s, mode);
}

/* ---- Unified LSPosed APK installer ---- */

static bool ensure_hook_apk(const char *moddir) {
    char apk[PATH_MAX];
    snprintf(apk, sizeof(apk), "%s/apk/YunluoHyperOSFixes.apk", moddir);
    if (!file_exists(apk)) {
        snprintf(apk, sizeof(apk), "%s/A2dpSettingsHook.apk", moddir);
        if (!file_exists(apk)) return true;
    }
    char boot[16];
    prop_get("sys.boot_completed", boot, sizeof(boot));
    if (strcmp(boot, "1") != 0) return false;
    if (!file_exec(ANDROID_PM)) return false;

    char ds_cmd[256];
    snprintf(ds_cmd, sizeof(ds_cmd),
             "/system/bin/dumpsys package %s </dev/null 2>/dev/null | awk '/versionCode=/{sub(/.*versionCode=/,\"\"); sub(/[[:space:]].*/,\"\"); print; exit}'",
             HOOK_PKG);
    char vc_buf[32] = "";
    run_sh_cmd(ds_cmd, vc_buf, sizeof(vc_buf), 4000);
    int cur_vc = atoi(trim_ws(vc_buf));
    if (cur_vc < HOOK_VER) {
        const char *tmp = "/data/local/tmp/YunluoHyperOSFixes.apk";
        if (!copy_file_atomic(apk, tmp, 0, 0, 0644, SELINUX_SHELL_DATA_CTX)) return false;
        char inst_out[1024];
        char *iav[] = { ANDROID_PM, "install", "-r", "-d", (char *)tmp, NULL };
        run_exec_capture(iav, inst_out, sizeof(inst_out), 15000, false);
        unlink(tmp);
        char *t = trim_ws(inst_out);
        log_msg("unified lsposed apk install: %s", t);
        if (!strcasestr(t, "Success")) return false;
    }

    char *chk[] = { ANDROID_PM, "path", HOOK_PKG, NULL };
    if (run_exec_capture(chk, NULL, 0, 4000, false) != 0) return false;

    if (file_exec(LSPD_CLI)) {
        char *en[] = { LSPD_CLI, "modules", "enable", HOOK_PKG, NULL };
        char *sc[] = { LSPD_CLI, "scope", "set", HOOK_PKG, "com.android.systemui/0", "com.android.settings/0", "com.android.bluetooth/0", NULL };
        run_exec_capture(en, NULL, 0, 5000, false);
        run_exec_capture(sc, NULL, 0, 5000, false);
    }

    static const char *const old_pkgs[] = {
        "io.github.yunluo.btbigtile",
        "io.github.yunluo.snapshotblur",
        "com.ayankarmakar913.a2dpsettingshook",
        "io.github.yunluo.aptxsinkexp",
        NULL
    };
    for (int i = 0; old_pkgs[i]; ++i) {
        char *pp[] = { ANDROID_PM, "path", (char *)old_pkgs[i], NULL };
        if (run_exec_capture(pp, NULL, 0, 3000, false) == 0) {
            char *un[] = { ANDROID_PM, "uninstall", (char *)old_pkgs[i], NULL };
            run_exec_capture(un, NULL, 0, 5000, false);
            log_msg("removed superseded standalone hook apk: %s", old_pkgs[i]);
        }
    }
    return true;
}

/* ---- Status & diagnostics ---- */

static void show_status(void) {
    int m = current_mode();
    char *prev_raw = read_file_alloc(PREV_MODE_MARKER, 64, NULL);
    const char *prev = "none";
    if (prev_raw) {
        char *pt = trim_ws(prev_raw);
        if (!strcmp(pt, "sink") || !strcmp(pt, "source")) prev = !strcmp(pt, "sink") ? "sink" : "source";
        free(prev_raw);
    }
    const char *ap = (m == MODE_SOURCE) ? "unavailable (Input/Dual)" : (autopair_enabled() ? "ON (discoverable)" : "OFF");
    bool hrun = find_helper_daemon_pid() > 1;
    char ps[16], pk[16], pt[16], pc[16];
    prop_get("bluetooth.profile.a2dp.source.enabled", ps, sizeof(ps));
    prop_get("bluetooth.profile.a2dp.sink.enabled", pk, sizeof(pk));
    prop_get("bluetooth.profile.avrcp.target.enabled", pt, sizeof(pt));
    prop_get("bluetooth.profile.avrcp.controller.enabled", pc, sizeof(pc));
    const char *ov = overlay_lookup_true() ? "true" : "false";
    const char *np = "not needed";
    if (native_needs_patch(m)) {
        if (bt_uses_patched_jni(m)) np = "active";
        else if (ns_has_mount("1", BT_JNI, path_basename(target_patched_jni(m)))) np = "mounted (BT restart needed)";
        else np = "inactive";
    }

    puts("=== A2DP mode status (yunluo HyperOS 4) ===");
    printf("mode:                      %s\n",
           m == MODE_SINK ? "INPUT / SINK (tablet receives audio)" :
           m == MODE_SOURCE ? "OUTPUT / SOURCE (normal Bluetooth output)" :
           "DUAL / CONCURRENT (source+sink, EXPERIMENTAL)");
    printf("previous mode:             %s\n", prev);
    printf("always discoverable:       %s\n", ap);
    printf("helper guard:              %s\n", hrun ? "running" : "stopped");
    printf("source property:           %s\n", ps);
    printf("sink property:             %s\n", pk);
    printf("avrcp tgt / ctrl:          %s / %s\n", pt, pc);
    printf("audio focus overlay:       %s\n", ov);
    printf("native sink patch:         %s\n", np);

    char conn_line[512] = "";
    if (hrun && file_exists(HELPER_CONNECTED_FILE)) {
        char *cf = read_file_alloc(HELPER_CONNECTED_FILE, 512, NULL);
        if (cf) {
            char *nl = strchr(cf, '\n');
            if (nl) *nl = '\0';
            snprintf(conn_line, sizeof(conn_line), "%s", trim_ws(cf));
            free(cf);
        }
    }
    char sc_buf[4096];
    char sc_out[8192];
    snprintf(sc_buf, sizeof(sc_buf),
        "/system/bin/timeout 5 /system/bin/dumpsys bluetooth_manager 2>/dev/null | awk -v ext_conn='%s' '"
        "function flush_scb(c){if(scb_in_use==\"true\"&&scb_peer!=\"\"){c=(scb_conf!=\"\"&&scb_conf!=\"None\"&&scb_conf!=\"Invalid\"&&scb_conf!=\"null\")?scb_conf:scb_sep;if(c!=\"\"&&c!=\"None\"&&c!=\"Invalid\"&&c!=\"null\")scb_codec[scb_peer]=c}scb_sep=\"\";scb_conf=\"\";scb_peer=\"\";scb_in_use=\"\"}"
        "/A2DP Sink State/{sec=\"sink\"}/A2DP Source State/{sec=\"src\"}/^Profile: /{sec=\"\";sm_tail=\"\";sm_conn=0}"
        "/A2dpStateMachine for /{sm_tail=\"\";sm_conn=0;if(match($0,/([0-9A-Fa-f]{2}|[Xx]{2}):([0-9A-Fa-f]{2}|[Xx]{2}):([0-9A-Fa-f]{2}|[Xx]{2}):([0-9A-Fa-f]{2}|[Xx]{2}):[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}/))sm_tail=tolower(substr($0,RSTART+RLENGTH-5,5))}"
        "sm_tail!=\"\"&&/mConnectionState:/{sm_conn=($0~/CONNECTED/&&$0!~/DISCONNECTED/)?1:0}"
        "sm_tail!=\"\"&&sm_conn&&/mCodecConfig:/{if(match($0,/codecName:[^,}]+/)){cname=substr($0,RSTART+10,RLENGTH-10);if(cname!=\"\"&&cname!=\"null\"&&cname!=\"None\"&&cname!=\"Invalid\"){if(cname==\"LHDC\"&&match($0,/mCodecType:[0-9]+/)){ct=substr($0,RSTART+11,RLENGTH-11)+0;if(ct==19)cname=\"LHDCv5\";else if(ct==18)cname=\"LHDCv3\";else if(ct==17)cname=\"LHDCv2\"}src_codec[sm_tail]=cname}}}"
        "/^AVDTP Stack State:/{flush_scb();in_avdtp=1;in_scb=0;next}in_avdtp&&(/^Socket Events:/||/^[A-Z]/){flush_scb();in_avdtp=0;in_scb=0}"
        "in_avdtp&&/^[[:space:]]*Stream control block:/{flush_scb();in_scb=1;next}in_avdtp&&in_scb&&/^[[:space:]]*$/{flush_scb();in_scb=0;next}"
        "in_avdtp&&in_scb&&/^[[:space:]]*SEP codec:/{l=$0;sub(/^[[:space:]]*SEP codec:[[:space:]]*/,\"\",l);gsub(/[[:space:]]+$/,\"\",l);scb_sep=l}"
        "in_avdtp&&in_scb&&/^[[:space:]]*Configured codec:/{l=$0;sub(/^[[:space:]]*Configured codec:[[:space:]]*/,\"\",l);gsub(/[[:space:]]+$/,\"\",l);scb_conf=l}"
        "in_avdtp&&in_scb&&/^[[:space:]]*Channel control block peer:/{if(match($0,/[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}[[:space:]]*$/))scb_peer=tolower(substr($0,RSTART,5))}"
        "in_avdtp&&in_scb&&/^[[:space:]]*In use:/{if($0~/true/)scb_in_use=\"true\"}"
        "!ext_conn&&(sec==\"sink\"||sec==\"src\")&&/Active peer:/{v=$3;if(v!=\"\"&&v!=\"null\"&&v!=\"00:00:00:00:00:00\"&&!seen[v]++)peers=(peers?peers\", \":\"\")v}"
        "/A2DP Source State|A2DP Sink State|SDP A2DP|A2dpSinkService|Active Device =|Desired Volume Strategy|mVolumeHandler/{nm=$0;gsub(/^[[:space:]]+|[[:space:]]+$/,\"\",nm);if(!ls[nm]++&&n<14)lines[++n]=$0}"
        "END{flush_scb();c=ext_conn?ext_conn:(peers?peers:\"none\");if(c!=\"none\"){m=split(c,devs,/[[:space:]]*,[[:space:]]*/);oc=\"\";for(i=1;i<=m;i++){d=devs[i];if(d==\"\")continue;t=\"\";if(match(d,/([0-9A-Fa-f]{2}|[Xx]{2}):([0-9A-Fa-f]{2}|[Xx]{2}):([0-9A-Fa-f]{2}|[Xx]{2}):([0-9A-Fa-f]{2}|[Xx]{2}):[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}/))t=tolower(substr(d,RSTART+RLENGTH-5,5));co=(t!=\"\"&&scb_codec[t]!=\"\")?scb_codec[t]:((t!=\"\"&&src_codec[t]!=\"\")?src_codec[t]:\"\");if(co!=\"\")d=d\" [\"co\"]\";oc=(oc?oc\", \":\"\")d}if(oc!=\"\")c=oc}print \"connected devices:         \"c;print \"\";for(i=1;i<=n;i++)print lines[i]}'",
        conn_line);
    if (run_sh_cmd(sc_buf, sc_out, sizeof(sc_out), 6000) == 0 && sc_out[0]) fputs(sc_out, stdout);
    fflush(stdout);
}

static void capture_diag(int lines) {
    if (lines <= 0) lines = 350;
    const char *dir = "/data/adb";
    static const char *const dirs[] = { "/storage/emulated/0/Download", "/sdcard/Download", "/data/media/0/Download", "/data/adb", NULL };
    for (int i = 0; dirs[i]; ++i) {
        if (dir_exists(dirs[i])) { dir = dirs[i]; break; }
    }
    time_t now = time(NULL);
    struct tm tmv;
    localtime_r(&now, &tmv);
    char out_path[PATH_MAX];
    snprintf(out_path, sizeof(out_path), "%s/a2dp_sink_yunluo_diag_%04d%02d%02d_%02d%02d%02d.txt",
             dir, tmv.tm_year + 1900, tmv.tm_mon + 1, tmv.tm_mday, tmv.tm_hour, tmv.tm_min, tmv.tm_sec);

    char script[8192];
    snprintf(script, sizeof(script),
        "{ "
        "echo '=== A2DP Sink/Source Diagnostics (yunluo HyperOS 4, native-hybrid) ==='; "
        "echo \"date: $(date)\"; "
        "echo \"uptime: $(uptime 2>/dev/null || cat /proc/uptime 2>/dev/null)\"; "
        "echo \"module: $(grep '^version=' '%s/module.prop' 2>/dev/null | cut -d= -f2) ($(grep '^versionCode=' '%s/module.prop' 2>/dev/null | cut -d= -f2))\"; "
        "echo \"rom: $(/system/bin/getprop ro.build.display.id) / $(/system/bin/getprop ro.mi.os.version.name)\"; "
        "echo \"sdk: $(/system/bin/getprop ro.build.version.sdk)\"; echo; "
        "'%s/bin/a2dp-core' status; echo; "
        "echo '=== Module Files, Markers & Flags ==='; "
        "ls -la '%s' '%s/bin' /data/adb/a2dp_sink_yunluo* /data/local/tmp/a2dp_sink_yunluo* 2>&1 || true; "
        "echo; echo '=== Overlay & Properties ==='; "
        "/system/bin/cmd overlay list --user 0 %s 2>&1 || true; "
        "/system/bin/getprop | grep -iE 'bluetooth\\.(profile|a2dp)\\.|persist\\.bluetooth\\.|bluetooth\\.device\\.|log\\.tag\\.(A2dp|Avrcp|Headset)' | sort; "
        "echo; echo '=== Guard Locks & Connected Cache ==='; "
        "cat '%s' 2>/dev/null || echo '(none)'; "
        "echo '-- connected --'; cat '%s' 2>/dev/null || echo '(none)'; "
        "echo; echo '=== Native Patch Cache & Mounts ==='; "
        "ls -la '%s' '%s' '%s' '%s' 2>&1 || true; "
        "cat '%s' 2>/dev/null || true; "
        "grep -n 'libbluetooth_jni' /proc/1/mountinfo 2>/dev/null || echo 'pid1: unmounted'; "
        "for _zp in $(pidof zygote64 zygote 2>/dev/null); do echo \"zygote($_zp):\"; grep 'libbluetooth_jni' \"/proc/$_zp/mountinfo\" 2>/dev/null || echo '  unmounted'; done; "
        "_btp=$(pidof com.android.bluetooth 2>/dev/null | awk '{print $1}'); "
        "[ -n \"$_btp\" ] && grep 'libbluetooth_jni' \"/proc/$_btp/maps\" 2>/dev/null | head -n 4 || true; "
        "echo; echo '=== Processes ==='; "
        "ps -A 2>/dev/null | grep -iE 'bluetooth|A2dpHelperMain|A2dpSinkHelper|a2dp-core' || true; "
        "echo; echo '=== Module Log ==='; cat '%s' 2>/dev/null || true; "
        "echo; echo '=== Helper Log ==='; cat '%s' 2>/dev/null || true; "
        "echo; echo '=== Recent Logcat (last %d matches) ==='; "
        "/system/bin/logcat -d -b main,system -t 8000 2>/dev/null | grep -iE 'a2dp|avrcp|BluetoothManagerService|AdapterService|AudioService|AudioFocus|AudioFlinger|MediaFocusControl|A2dpHelperMain|helper-ex|bt_btif|bta_av|btif_av' | tail -n %d || true; "
        "} > '%s' 2>&1",
        g_moddir, g_moddir, g_moddir, g_moddir, g_moddir,
        OVERLAY_TARGET, GUARD_LOCKS_FILE, HELPER_CONNECTED_FILE,
        PATCHED_JNI, PATCHED_META, PATCHED_SRC_JNI, PATCHED_SRC_META, PATCHED_META,
        LOG_FILE, HELPER_LOG, lines, lines, out_path);
    run_sh_cmd(script, NULL, 0, 25000);
    chmod(out_path, 0664);
    printf("Saved diagnostics log to:\n%s\n\n", out_path);
    show_status();
}

/* ---- Lifecycle subcommands ---- */

static int cmd_switch_mode(int target, bool save_prev_from_cur, bool idempotent_conc) {
    int cur = current_mode();
    if (idempotent_conc && target == MODE_CONCURRENT && cur == MODE_CONCURRENT) {
        sync_global_state(0);
        show_status();
        return 0;
    }

    put_global(GLOBAL_BUSY_KEY, "1");
    g_busy_trap_active = true;
    atexit(on_exit_clear_busy);

    mkdir_p("/data/adb", 0700);
    if (target == MODE_SOURCE) {
        unlink(CONCURRENT_MARKER);
        unlink(PREV_MODE_MARKER);
        touch_file(MODE_MARKER, 0644);
    } else if (target == MODE_SINK) {
        unlink(MODE_MARKER);
        unlink(CONCURRENT_MARKER);
        unlink(PREV_MODE_MARKER);
    } else {
        if (save_prev_from_cur) {
            char pv[16];
            snprintf(pv, sizeof(pv), "%s\n", mode_name(cur));
            write_text_file(PREV_MODE_MARKER, pv, 0644);
        }
        unlink(MODE_MARKER);
        touch_file(CONCURRENT_MARKER, 0644);
    }

    if (!apply_mode_props(target, false)) {
        puts("Could not set properties.");
        return 1;
    }
    restart_bluetooth(target, true, true);
    if (g_busy_trap_active) {
        g_busy_trap_active = false;
        sync_global_state(0);
    }
    puts("");
    show_status();
    return 0;
}

static int cmd_post_fs_data(void) {
    int m = current_mode();
    apply_mode_props(m, false);
    return 0;
}

static int cmd_service(void) {
    write_wrapper_bin();
    int m = current_mode();

    /* Wait for apexd to expose libbluetooth_jni.so */
    for (int i = 0; i < 40; ++i) {
        if (file_exists(BT_JNI)) break;
        msleep(500);
    }
    if (!ensure_native_bt_patch(m)) log_msg("WARNING: initial ensure_native_bt_patch failed");

    /* Wait for boot_completed */
    for (int i = 0; i < 60; ++i) {
        char b[16];
        prop_get("sys.boot_completed", b, sizeof(b));
        if (!strcmp(b, "1")) break;
        msleep(1000);
    }

    /* Wait briefly for OverlayManagerService */
    for (int i = 0; i < 10; ++i) {
        char *av[] = { ANDROID_CMD, "overlay", "list", "--user", "0", OVERLAY_TARGET, NULL };
        if (run_exec_capture(av, NULL, 0, 2000, false) == 0) break;
        msleep(1000);
    }

    apply_mode_props(m, true);
    ensure_native_bt_patch(m);
    if (m != MODE_SOURCE) {
        for (int r = 0; r < 3; ++r) {
            if (ensure_audio_focus_overlay()) break;
            msleep(1000);
        }
    }

    msleep(2000);
    bt_snap_t s;
    poll_bt_snapshot(&s);
    if (s.bt_on && (!snap_states_ok(&s, m) || !bt_uses_patched_jni(m))) {
        log_msg("WARNING: BT boot state/patch mismatch for %s; restarting Bluetooth", mode_name(m));
        restart_bluetooth(m, true, false);
    }

    sync_helper_flags();
    sync_global_state(0);
    start_helper_daemon(false);
    return 0;
}

static int cmd_customize(void) {
    if (file_exists(BT_JNI)) {
        int fd = open(BT_JNI, O_RDONLY | O_CLOEXEC);
        if (fd >= 0) {
            struct stat st;
            if (fstat(fd, &st) == 0 && st.st_size > 0) {
                uint8_t *m = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
                if (m != MAP_FAILED) {
                    static const char needle[] = "return as codec_config is null";
                    if (memmem(m, (size_t)st.st_size, needle, sizeof(needle) - 1))
                        puts("- A2DP: native codec_config guard detected (auto-patch enabled on Input/Dual).");
                    else
                        puts("- A2DP: native codec_config guard absent (no native patch required).");
                    munmap(m, (size_t)st.st_size);
                }
            }
            close(fd);
        }
    }

    if (!file_exists(MODE_MARKER) && !file_exists(CONCURRENT_MARKER) && !dir_exists("/data/adb/modules/a2dp_sink_yunluo")) {
        mkdir_p("/data/adb", 0700);
        unlink(CONCURRENT_MARKER);
        unlink(PREV_MODE_MARKER);
        unlink(AUTOPAIR_MARKER);
        touch_file(MODE_MARKER, 0644);
        puts("- A2DP fresh install: default mode set to Output (Always discoverable: OFF).");
    } else {
        puts("- A2DP upgrade detected: preserving existing mode & Always discoverable markers.");
    }
    write_wrapper_bin();
    puts("- A2DP CLI wrapper updated: /data/adb/a2dp-sink-yunluo");
    return 0;
}

static int cmd_uninstall(void) {
    stop_helper_daemon();
    disable_audio_focus_overlay();
    umount_native_bt_patch();
    apply_mode_props(MODE_SOURCE, false);
    prop_set("bluetooth.profile.bap.unicast.client.enabled", "true");
    prop_set("persist.bluetooth.disable.mihc", "false");
    prop_del("persist.bluetooth.opus.enabled");
    prop_del("bluetooth.a2dp.source.aac_priority.config");

    static const char *const rm_list[] = {
        MODE_MARKER, CONCURRENT_MARKER, PREV_MODE_MARKER, AUTOPAIR_MARKER, WRAPPER_BIN,
        GUARD_LOCKS_FILE,
        PATCHED_JNI, PATCHED_JNI ".tmp", PATCHED_META,
        PATCHED_SRC_JNI, PATCHED_SRC_JNI ".tmp", PATCHED_SRC_META,
        HELPER_DEX_TMP, HELPER_SINK_FLAG, HELPER_CONCURRENT_FLAG, HELPER_SOURCE_FLAG,
        HELPER_AUTOPAIR_FLAG, HELPER_PID, HELPER_CONNECTED_FILE, HELPER_WAKE_FIFO,
        HELPER_LOG, HELPER_LOG ".tmp",
        LOG_FILE, LOG_FILE ".tmp",
        NULL
    };
    for (int i = 0; rm_list[i]; ++i) unlink(rm_list[i]);

    delete_global(GLOBAL_MODE_KEY);
    delete_global(GLOBAL_SEARCHABLE_KEY);
    delete_global(GLOBAL_BUSY_KEY);
    delete_global(GLOBAL_CMD_KEY);
    return 0;
}

static void resolve_moddir(void) {
    const char *env = getenv("MODDIR");
    if (env && env[0] == '/') {
        snprintf(g_moddir, sizeof(g_moddir), "%s", env);
        return;
    }
    char exe[PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", exe, sizeof(exe) - 1);
    if (n > 0) {
        exe[n] = '\0';
        char *slash = strrchr(exe, '/');
        if (slash) {
            *slash = '\0';
            if (strlen(exe) > 4 && !strcmp(exe + strlen(exe) - 4, "/bin")) {
                exe[strlen(exe) - 4] = '\0';
            }
            if (exe[0] == '/') {
                snprintf(g_moddir, sizeof(g_moddir), "%s", exe);
                return;
            }
        }
    }
}

static void detach_and_exec_self(int argc, char **argv, int start_idx) {
    pid_t p1 = fork();
    if (p1 < 0) _exit(1);
    if (p1 > 0) {
        int st = 0;
        while (waitpid(p1, &st, 0) < 0 && errno == EINTR) {}
        _exit(0);
    }
    setsid();
    pid_t p2 = fork();
    if (p2 < 0) _exit(1);
    if (p2 > 0) _exit(0);

    int dn = open("/dev/null", O_RDONLY);
    if (dn >= 0) { dup2(dn, 0); if (dn > 2) close(dn); }
    int lf = open(LOG_FILE, O_WRONLY | O_CREAT | O_APPEND, 0644);
    if (lf >= 0) { dup2(lf, 1); dup2(lf, 2); if (lf > 2) close(lf); }
    long maxfd = sysconf(_SC_OPEN_MAX);
    if (maxfd < 64 || maxfd > 1024) maxfd = 1024;
    for (int fd = 3; fd < (int)maxfd; ++fd) close(fd);

    move_self_to_root_cgroups();
    char self[PATH_MAX] = "/data/adb/modules/yunluo_hyperos_fixes/bin/a2dp-core";
    ssize_t n = readlink("/proc/self/exe", self, sizeof(self) - 1);
    if (n > 0) self[n] = '\0';

    int cnt = argc - start_idx;
    char **nav = calloc((size_t)cnt + 2, sizeof(char *));
    if (!nav) _exit(1);
    nav[0] = self;
    for (int i = 0; i < cnt; ++i) nav[i + 1] = argv[start_idx + i];
    nav[cnt + 1] = NULL;
    execv(self, nav);
    _exit(127);
}

int main(int argc, char **argv) {
    resolve_moddir();
    int ai = 1;
    if (ai < argc && !strcmp(argv[ai], "--detach")) {
        detach_and_exec_self(argc, argv, ai + 1);
        return 0;
    }

    const char *act = (ai < argc) ? argv[ai] : "toggle";

    if (!strcmp(act, "status") || !strcmp(act, "state")) {
        show_status();
        return 0;
    }
    if (!strcmp(act, "post-fs-data")) return cmd_post_fs_data();
    if (!strcmp(act, "service")) return cmd_service();
    if (!strcmp(act, "customize")) return cmd_customize();
    if (!strcmp(act, "uninstall")) return cmd_uninstall();
    if (!strcmp(act, "sync-global")) {
        int b = (ai + 1 < argc) ? atoi(argv[ai + 1]) : 0;
        sync_global_state(b);
        return 0;
    }
    if (!strcmp(act, "ensure-hook-apk")) {
        const char *md = (ai + 1 < argc) ? argv[ai + 1] : g_moddir;
        return ensure_hook_apk(md) ? 0 : 1;
    }
    if (!strcmp(act, "ensure-patch")) {
        int m = (ai + 1 < argc) ? parse_mode_str(argv[ai + 1]) : current_mode();
        if (m < 0) m = current_mode();
        return ensure_native_bt_patch(m) ? 0 : 1;
    }
    if (!strcmp(act, "start-daemon")) {
        bool force = (ai + 1 < argc && !strcmp(argv[ai + 1], "force"));
        return start_helper_daemon(force) ? 0 : 1;
    }
    if (!strcmp(act, "stop-daemon")) {
        stop_helper_daemon();
        return 0;
    }
    if (!strcmp(act, "source") || !strcmp(act, "off") || !strcmp(act, "disable") || !strcmp(act, "output")) {
        int rc = cmd_switch_mode(MODE_SOURCE, false, false);
        if (rc == 0) puts("\nOutput (Source) mode active.");
        return rc;
    }
    if (!strcmp(act, "sink") || !strcmp(act, "on") || !strcmp(act, "enable") || !strcmp(act, "input")) {
        int rc = cmd_switch_mode(MODE_SINK, false, false);
        if (rc == 0) puts("\nInput (Sink) mode active.");
        return rc;
    }
    if (!strcmp(act, "set-mode")) {
        if (ai + 1 >= argc) { puts("Usage: a2dp-core set-mode [source|sink|concurrent]"); return 1; }
        int t = parse_mode_str(argv[ai + 1]);
        if (t < 0) { puts("Usage: a2dp-core set-mode [source|sink|concurrent]"); return 1; }
        return cmd_switch_mode(t, t == MODE_CONCURRENT, true);
    }
    if (!strcmp(act, "concurrent") || !strcmp(act, "both") || !strcmp(act, "dual")) {
        if (current_mode() == MODE_CONCURRENT) {
            char *pv = read_file_alloc(PREV_MODE_MARKER, 32, NULL);
            int target = (pv && !strcmp(trim_ws(pv), "source")) ? MODE_SOURCE : MODE_SINK;
            free(pv);
            printf("Exiting Dual mode; restoring previous mode (%s)...\n", mode_name(target));
            unlink(PREV_MODE_MARKER);
            return cmd_switch_mode(target, false, false);
        }
        return cmd_switch_mode(MODE_CONCURRENT, true, false);
    }
    if (!strcmp(act, "toggle")) {
        int cur = current_mode();
        if (cur == MODE_CONCURRENT) {
            char *pv = read_file_alloc(PREV_MODE_MARKER, 32, NULL);
            int target = (pv && !strcmp(trim_ws(pv), "source")) ? MODE_SOURCE : MODE_SINK;
            free(pv);
            unlink(PREV_MODE_MARKER);
            return cmd_switch_mode(target, false, false);
        }
        return cmd_switch_mode(cur == MODE_SOURCE ? MODE_SINK : MODE_SOURCE, false, false);
    }
    if (!strcmp(act, "searchable") || !strcmp(act, "autopair") || !strcmp(act, "discoverable") || !strcmp(act, "pair")) {
        const char *sub = (ai + 1 < argc) ? argv[ai + 1] : "toggle";
        if (!set_autopair(sub)) return 1;
        sync_global_state(0);
        puts("");
        show_status();
        return 0;
    }
    if (!strcmp(act, "restart") || !strcmp(act, "reload") || !strcmp(act, "reset")) {
        int m = current_mode();
        sync_global_state(1);
        g_busy_trap_active = true;
        atexit(on_exit_clear_busy);
        printf("Restarting Bluetooth in %s mode...\n", mode_name(m));
        restart_bluetooth(m, false, true);
        if (g_busy_trap_active) {
            g_busy_trap_active = false;
            sync_global_state(0);
        }
        puts("");
        show_status();
        return 0;
    }
    if (!strcmp(act, "diag") || !strcmp(act, "debug") || !strcmp(act, "logs")) {
        int ln = (ai + 1 < argc) ? atoi(argv[ai + 1]) : 350;
        capture_diag(ln);
        return 0;
    }

    puts("Usage: a2dp-core [toggle|on|off|concurrent|set-mode <source|sink|concurrent>|searchable [on|off|toggle]|restart|status|diag [lines]]");
    return 1;
}

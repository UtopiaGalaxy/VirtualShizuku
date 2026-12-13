#include <jni.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>
#include <cerrno>
#include <cstring>
#include <cstdlib>
#include <cstdio>
#include <mutex>
#include <string>
#include <vector>
#include <atomic>

#include <android/log.h>
#include "Dobby/dobby.h"
#include "xdl.h"

#define LOG_TAG "NetworkScope"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

/*
 * Process local network guard.
 *
 * Installed only inside a virtual app process (the host never calls set_network_policy). Because
 * every virtual app has its own process, per app network blocking, LAN blocking, DNS blocklists
 * and a SOCKS5/HTTP CONNECT proxy can be enforced without root and without a system firewall.
 */

static std::atomic<bool> g_blockAll{false};
static std::atomic<bool> g_blockLan{false};
static std::atomic<int> g_proxyType{0};
static std::atomic<int> g_proxyPort{0};

static std::mutex g_configMutex;
static std::string g_proxyHost;
static std::string g_proxyUser;
static std::string g_proxyPass;
static std::vector<std::string> g_blockedDomains;

static int (*orig_connect)(int, const struct sockaddr *, socklen_t) = nullptr;
static int (*orig_getaddrinfo)(const char *, const char *, const struct addrinfo *,
                               struct addrinfo **) = nullptr;
// Android's libcore uses android_getaddrinfofornet() rather than the plain getaddrinfo()
// symbol, so the DNS blocklist has to cover this entry point as well.
static int (*orig_android_getaddrinfofornet)(const char *, const char *,
                                             const struct addrinfo *, unsigned, unsigned,
                                             struct addrinfo **) = nullptr;
static int (*orig_android_getaddrinfofornetcontext)(const char *, const char *,
                                                    const struct addrinfo *, const void *,
                                                    struct addrinfo **) = nullptr;
static ssize_t (*orig_sendto)(int, const void *, size_t, int,
                              const struct sockaddr *, socklen_t) = nullptr;

static std::once_flag g_hookOnce;

static void install_hooks();

static bool is_loopback(const struct sockaddr *addr) {
    if (addr == nullptr) return false;
    if (addr->sa_family == AF_INET) {
        auto *in = (const struct sockaddr_in *) addr;
        return (ntohl(in->sin_addr.s_addr) >> 24) == 127;
    }
    if (addr->sa_family == AF_INET6) {
        auto *in6 = (const struct sockaddr_in6 *) addr;
        return IN6_IS_ADDR_LOOPBACK(&in6->sin6_addr);
    }
    return false;
}

static bool is_private_address(const struct sockaddr *addr) {
    if (addr == nullptr) return false;
    if (addr->sa_family == AF_INET) {
        uint32_t ip = ntohl(((const struct sockaddr_in *) addr)->sin_addr.s_addr);
        uint32_t a = (ip >> 24) & 0xff;
        uint32_t b = (ip >> 16) & 0xff;
        if (a == 10) return true;
        if (a == 172 && b >= 16 && b <= 31) return true;
        if (a == 192 && b == 168) return true;
        if (a == 169 && b == 254) return true;
        if (a == 100 && b >= 64 && b <= 127) return true;
        if (a == 127) return true;
        if (a == 0) return true;
        return false;
    }
    if (addr->sa_family == AF_INET6) {
        auto *in6 = (const struct sockaddr_in6 *) addr;
        if (IN6_IS_ADDR_LOOPBACK(&in6->sin6_addr) || IN6_IS_ADDR_LINKLOCAL(&in6->sin6_addr)
            || IN6_IS_ADDR_SITELOCAL(&in6->sin6_addr)) {
            return true;
        }
        const uint8_t *b = in6->sin6_addr.s6_addr;
        if ((b[0] & 0xfe) == 0xfc) return true;
        return false;
    }
    return false;
}

static bool ends_with(const std::string &value, const std::string &suffix) {
    if (value.size() < suffix.size()) return false;
    return value.compare(value.size() - suffix.size(), suffix.size(), suffix) == 0;
}

static bool domain_blocked(const char *host) {
    if (host == nullptr || host[0] == '\0') return false;
    std::string name(host);
    for (char &c : name) {
        if (c >= 'A' && c <= 'Z') c = (char) (c - 'A' + 'a');
    }
    while (!name.empty() && name.back() == '.') name.pop_back();
    std::lock_guard<std::mutex> lock(g_configMutex);
    for (const auto &domain : g_blockedDomains) {
        if (name == domain || ends_with(name, "." + domain)) {
            return true;
        }
    }
    return false;
}

static bool is_local_name(const char *host) {
    if (host == nullptr) return true;
    std::string name(host);
    for (char &c : name) {
        if (c >= 'A' && c <= 'Z') c = (char) (c - 'A' + 'a');
    }
    return name == "localhost" || name == "127.0.0.1" || name == "::1"
           || name == "ip6-localhost";
}

static int proxy_mode() {
    return g_proxyType.load(std::memory_order_relaxed);
}

static bool send_all(int fd, const void *data, size_t length) {
    const char *cursor = (const char *) data;
    size_t sent = 0;
    while (sent < length) {
        ssize_t n = send(fd, cursor + sent, length - sent, 0);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        sent += (size_t) n;
    }
    return true;
}

static bool recv_all(int fd, void *data, size_t length) {
    char *cursor = (char *) data;
    size_t received = 0;
    while (received < length) {
        ssize_t n = recv(fd, cursor + received, length - received, 0);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (n == 0) return false;
        received += (size_t) n;
    }
    return true;
}

static bool connect_tcp_host(int fd, const std::string &host, int port) {
    if (host.empty() || port <= 0 || port > 65535) return false;
    struct addrinfo hints{};
    hints.ai_family = AF_UNSPEC;
    hints.ai_socktype = SOCK_STREAM;
    char service[16];
    snprintf(service, sizeof(service), "%d", port);
    struct addrinfo *result = nullptr;
    int rc = orig_getaddrinfo ? orig_getaddrinfo(host.c_str(), service, &hints, &result)
                              : getaddrinfo(host.c_str(), service, &hints, &result);
    if (rc != 0 || result == nullptr) return false;
    bool connected = false;
    for (struct addrinfo *ai = result; ai != nullptr; ai = ai->ai_next) {
        int n = orig_connect ? orig_connect(fd, ai->ai_addr, ai->ai_addrlen)
                             : connect(fd, ai->ai_addr, ai->ai_addrlen);
        if (n == 0) {
            connected = true;
            break;
        }
    }
    freeaddrinfo(result);
    return connected;
}

static bool socks5_handshake(int fd, const struct sockaddr *target, const std::string &user,
                             const std::string &pass) {
    bool auth = !user.empty();
    unsigned char greeting[4];
    int greetingLength;
    if (auth) {
        greeting[0] = 0x05;
        greeting[1] = 0x02;
        greeting[2] = 0x00;
        greeting[3] = 0x02;
        greetingLength = 4;
    } else {
        greeting[0] = 0x05;
        greeting[1] = 0x01;
        greeting[2] = 0x00;
        greetingLength = 3;
    }
    if (!send_all(fd, greeting, (size_t) greetingLength)) return false;
    unsigned char reply[2];
    if (!recv_all(fd, reply, 2)) return false;
    if (reply[0] != 0x05) return false;
    if (reply[1] == 0x02) {
        if (!auth) return false;
        std::vector<unsigned char> packet;
        packet.push_back(0x01);
        packet.push_back((unsigned char) user.size());
        packet.insert(packet.end(), user.begin(), user.end());
        packet.push_back((unsigned char) pass.size());
        packet.insert(packet.end(), pass.begin(), pass.end());
        if (!send_all(fd, packet.data(), packet.size())) return false;
        unsigned char authReply[2];
        if (!recv_all(fd, authReply, 2)) return false;
        if (authReply[1] != 0x00) return false;
    } else if (reply[1] != 0x00) {
        return false;
    }

    unsigned char request[4 + 16 + 2];
    size_t length = 4;
    request[0] = 0x05;
    request[1] = 0x01;
    request[2] = 0x00;
    int port = 0;
    if (target->sa_family == AF_INET) {
        auto *in = (const struct sockaddr_in *) target;
        request[3] = 0x01;
        memcpy(request + length, &in->sin_addr, 4);
        length += 4;
        port = ntohs(in->sin_port);
    } else if (target->sa_family == AF_INET6) {
        auto *in6 = (const struct sockaddr_in6 *) target;
        request[3] = 0x04;
        memcpy(request + length, &in6->sin6_addr, 16);
        length += 16;
        port = ntohs(in6->sin6_port);
    } else {
        return false;
    }
    request[length++] = (unsigned char) ((port >> 8) & 0xff);
    request[length++] = (unsigned char) (port & 0xff);
    if (!send_all(fd, request, length)) return false;

    unsigned char head[4];
    if (!recv_all(fd, head, 4)) return false;
    if (head[0] != 0x05 || head[1] != 0x00) return false;
    size_t skip;
    if (head[3] == 0x01) skip = 4 + 2;
    else if (head[3] == 0x03) {
        unsigned char nameLength = 0;
        if (!recv_all(fd, &nameLength, 1)) return false;
        skip = (size_t) nameLength + 2;
    } else if (head[3] == 0x04) skip = 16 + 2;
    else return false;
    std::vector<unsigned char> tail(skip);
    return recv_all(fd, tail.data(), skip);
}

static bool http_connect_handshake(int fd, const struct sockaddr *target,
                                   const std::string &user, const std::string &pass) {
    std::string host;
    int port = 0;
    char buffer[128];
    if (target->sa_family == AF_INET) {
        auto *in = (const struct sockaddr_in *) target;
        inet_ntop(AF_INET, &in->sin_addr, buffer, sizeof(buffer));
        host = buffer;
        port = ntohs(in->sin_port);
    } else if (target->sa_family == AF_INET6) {
        auto *in6 = (const struct sockaddr_in6 *) target;
        inet_ntop(AF_INET6, &in6->sin6_addr, buffer, sizeof(buffer));
        host = std::string("[") + buffer + "]";
        port = ntohs(in6->sin6_port);
    } else {
        return false;
    }
    snprintf(buffer, sizeof(buffer), "%d", port);
    std::string request = "CONNECT " + host + ":" + buffer + " HTTP/1.1\r\n";
    request += "Host: " + host + ":" + buffer + "\r\n";
    if (!user.empty()) {
        std::string token = user + ":" + pass;
        static const char *table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        std::string encoded;
        int value = 0, bits = -6;
        for (unsigned char c : token) {
            value = (value << 8) + c;
            bits += 8;
            while (bits >= 0) {
                encoded.push_back(table[(value >> bits) & 0x3f]);
                bits -= 6;
            }
        }
        if (bits > -6) encoded.push_back(table[((value << 8) >> (bits + 8)) & 0x3f]);
        while (encoded.size() % 4) encoded.push_back('=');
        request += "Proxy-Authorization: Basic " + encoded + "\r\n";
    }
    request += "\r\n";
    if (!send_all(fd, request.data(), request.size())) return false;

    std::string response;
    char c;
    while (response.size() < 8192) {
        if (!recv_all(fd, &c, 1)) return false;
        response.push_back(c);
        if (response.size() >= 4
            && response.compare(response.size() - 4, 4, "\r\n\r\n") == 0) {
            break;
        }
    }
    return response.find(" 200") != std::string::npos
           && response.find("HTTP/") == 0;
}

static int proxy_connect(int fd, const struct sockaddr *target) {
    std::string host;
    std::string user;
    std::string pass;
    int port;
    int mode;
    {
        std::lock_guard<std::mutex> lock(g_configMutex);
        host = g_proxyHost;
        user = g_proxyUser;
        pass = g_proxyPass;
        port = g_proxyPort.load(std::memory_order_relaxed);
        mode = proxy_mode();
    }
    if (host.empty() || port <= 0) return -1;
    if (!connect_tcp_host(fd, host, port)) {
        errno = ECONNREFUSED;
        return -1;
    }
    bool ok = mode == 1 ? socks5_handshake(fd, target, user, pass)
                        : http_connect_handshake(fd, target, user, pass);
    if (!ok) {
        errno = ECONNREFUSED;
        return -1;
    }
    return 0;
}

static int hooked_connect(int fd, const struct sockaddr *addr, socklen_t len) {
    install_hooks();
    if (addr != nullptr && addr->sa_family != AF_UNIX) {
        if (is_loopback(addr)) {
            return orig_connect(fd, addr, len);
        }
        if (g_blockAll.load(std::memory_order_relaxed)) {
            errno = EACCES;
            return -1;
        }
        if (g_blockLan.load(std::memory_order_relaxed) && is_private_address(addr)) {
            errno = EACCES;
            return -1;
        }
        if (proxy_mode() != 0) {
            return proxy_connect(fd, addr);
        }
    }
    return orig_connect(fd, addr, len);
}

static int dns_block_result(const char *node) {
    if (node == nullptr) return 0;
    if (domain_blocked(node)) {
        return EAI_NONAME;
    }
    if (g_blockAll.load(std::memory_order_relaxed) && !is_local_name(node)) {
        bool proxyHost = false;
        {
            std::lock_guard<std::mutex> lock(g_configMutex);
            proxyHost = !g_proxyHost.empty() && strcmp(node, g_proxyHost.c_str()) == 0;
        }
        if (!proxyHost) {
            return EAI_FAIL;
        }
    }
    return 0;
}

static int hooked_getaddrinfo(const char *node, const char *service,
                              const struct addrinfo *hints, struct addrinfo **res) {
    install_hooks();
    int blocked = dns_block_result(node);
    if (blocked != 0) return blocked;
    return orig_getaddrinfo(node, service, hints, res);
}

static int hooked_android_getaddrinfofornet(const char *node, const char *service,
                                            const struct addrinfo *hints, unsigned netId,
                                            unsigned mark, struct addrinfo **res) {
    install_hooks();
    int blocked = dns_block_result(node);
    if (blocked != 0) return blocked;
    return orig_android_getaddrinfofornet(node, service, hints, netId, mark, res);
}

static int hooked_android_getaddrinfofornetcontext(const char *node, const char *service,
                                                   const struct addrinfo *hints,
                                                   const void *netContext,
                                                   struct addrinfo **res) {
    install_hooks();
    int blocked = dns_block_result(node);
    if (blocked != 0) return blocked;
    return orig_android_getaddrinfofornetcontext(node, service, hints, netContext, res);
}

static ssize_t hooked_sendto(int fd, const void *buf, size_t len, int flags,
                             const struct sockaddr *dest, socklen_t addrlen) {
    install_hooks();
    if (dest != nullptr && dest->sa_family != AF_UNIX && !is_loopback(dest)) {
        if (g_blockAll.load(std::memory_order_relaxed)) {
            errno = EACCES;
            return -1;
        }
        if (g_blockLan.load(std::memory_order_relaxed) && is_private_address(dest)) {
            errno = EACCES;
            return -1;
        }
    }
    return orig_sendto(fd, buf, len, flags, dest, addrlen);
}

static void install_hooks() {
    std::call_once(g_hookOnce, []() {
        void *handle = xdl_open("libc.so", XDL_DEFAULT);
        if (handle == nullptr) {
            LOGD("Unable to open libc.so");
            return;
        }
        void *connectSymbol = xdl_dsym(handle, "connect", nullptr);
        void *getaddrinfoSymbol = xdl_dsym(handle, "getaddrinfo", nullptr);
        void *androidGetaddrinfoSymbol = xdl_dsym(handle, "android_getaddrinfofornet", nullptr);
        void *androidGetaddrinfoContextSymbol =
                xdl_dsym(handle, "android_getaddrinfofornetcontext", nullptr);
        void *sendtoSymbol = xdl_dsym(handle, "sendto", nullptr);
        if (connectSymbol != nullptr) {
            DobbyHook(connectSymbol, (void *) hooked_connect, (void **) &orig_connect);
        }
        if (getaddrinfoSymbol != nullptr) {
            DobbyHook(getaddrinfoSymbol, (void *) hooked_getaddrinfo,
                      (void **) &orig_getaddrinfo);
        }
        if (androidGetaddrinfoSymbol != nullptr) {
            DobbyHook(androidGetaddrinfoSymbol, (void *) hooked_android_getaddrinfofornet,
                      (void **) &orig_android_getaddrinfofornet);
        }
        if (androidGetaddrinfoContextSymbol != nullptr) {
            DobbyHook(androidGetaddrinfoContextSymbol,
                      (void *) hooked_android_getaddrinfofornetcontext,
                      (void **) &orig_android_getaddrinfofornetcontext);
        }
        if (sendtoSymbol != nullptr) {
            DobbyHook(sendtoSymbol, (void *) hooked_sendto, (void **) &orig_sendto);
        }
        xdl_close(handle);
        LOGD("Network hooks installed");
    });
}

static std::string to_string(JNIEnv *env, jstring value) {
    if (value == nullptr) return "";
    const char *chars = env->GetStringUTFChars(value, nullptr);
    std::string result = chars == nullptr ? "" : chars;
    if (chars != nullptr) env->ReleaseStringUTFChars(value, chars);
    return result;
}

extern "C" void set_network_policy(JNIEnv *env, jclass clazz, jboolean blockAll,
                                   jboolean blockLan, jobjectArray domains, jint proxyType,
                                   jstring proxyHost, jint proxyPort, jstring proxyUser,
                                   jstring proxyPass) {
    install_hooks();
    g_blockAll.store(blockAll == JNI_TRUE, std::memory_order_relaxed);
    g_blockLan.store(blockLan == JNI_TRUE, std::memory_order_relaxed);
    g_proxyType.store((int) proxyType, std::memory_order_relaxed);
    g_proxyPort.store((int) proxyPort, std::memory_order_relaxed);

    std::lock_guard<std::mutex> lock(g_configMutex);
    g_proxyHost = to_string(env, proxyHost);
    g_proxyUser = to_string(env, proxyUser);
    g_proxyPass = to_string(env, proxyPass);
    g_blockedDomains.clear();
    if (domains != nullptr) {
        jsize length = env->GetArrayLength(domains);
        for (jsize i = 0; i < length; i++) {
            auto item = (jstring) env->GetObjectArrayElement(domains, i);
            std::string domain = to_string(env, item);
            if (item != nullptr) env->DeleteLocalRef(item);
            if (domain.empty()) continue;
            for (char &c : domain) {
                if (c >= 'A' && c <= 'Z') c = (char) (c - 'A' + 'a');
            }
            g_blockedDomains.push_back(domain);
        }
    }
    LOGD("Network policy: blockAll=%d blockLan=%d proxy=%d domains=%zu",
         (int) blockAll, (int) blockLan, (int) proxyType, g_blockedDomains.size());
}

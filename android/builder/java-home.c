#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

/* OpenJDK's Linux launcher locates its JDK beside /proc/self/exe. On Android the
 * executable is installed with the APK while the JDK data is in the app cache.
 * Supply the bundled JDK directory only to libjli's installation lookup. */
static ssize_t java_executable(const char *path, char *buffer, size_t size, const void *caller) {
    const char *home = getenv("JAVA_HOME");
    const char *library = getenv("MINDUSTRY_JLI_LIBRARY");
    Dl_info owner;
    if (!home || !library || strcmp(path, "/proc/self/exe") || !dladdr(caller, &owner) ||
        !owner.dli_fname || !strstr(owner.dli_fname, library)) return -1;
    static const char suffix[] = "/bin/java";
    size_t length = strlen(home);
    if (size < length) {
        memcpy(buffer, home, size);
        return (ssize_t)size;
    }
    memcpy(buffer, home, length);
    size_t append = size - length;
    if (append > sizeof(suffix) - 1) append = sizeof(suffix) - 1;
    memcpy(buffer + length, suffix, append);
    return (ssize_t)(length + append);
}

ssize_t readlink(const char *path, char *buffer, size_t size) {
    ssize_t local = java_executable(path, buffer, size, __builtin_return_address(0));
    if (local >= 0) return local;
    ssize_t (*real_readlink)(const char *, char *, size_t) = dlsym(RTLD_NEXT, "readlink");
    return real_readlink(path, buffer, size);
}

ssize_t __readlink_chk(const char *path, char *buffer, size_t size, size_t capacity) {
    if (size > capacity) {
        errno = EINVAL;
        return -1;
    }
    ssize_t local = java_executable(path, buffer, size, __builtin_return_address(0));
    if (local >= 0) return local;
    ssize_t (*real_readlink)(const char *, char *, size_t) = dlsym(RTLD_NEXT, "readlink");
    return real_readlink(path, buffer, size);
}

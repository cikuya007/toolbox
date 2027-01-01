/*
 * Copyright (C) 2012 Steven Luo
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#include "process.h"

#include <sys/types.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <errno.h>
#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <termios.h>
#include <signal.h>

extern char **environ;

static int throwOutOfMemoryError(JNIEnv *env, const char *message)
{
    jclass exClass = env->FindClass("java/lang/OutOfMemoryError");
    if (!exClass) return -1;
    return env->ThrowNew(exClass, message);
}

static int throwIOException(JNIEnv *env, int errnum, const char *message)
{
    const char *errText = (errnum != 0) ? strerror(errnum) : message;
    __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "%s errno %s(%d)",
        message, errText, errnum);

    if (errnum != 0 && strcmp(errText, "Unknown error") != 0) {
        message = errText;
    }

    jclass exClass = env->FindClass("java/io/IOException");
    if (!exClass) return -1;
    return env->ThrowNew(exClass, message);
}

static void freeStringArray(char **arr)
{
    if (!arr) return;
    for (char **p = arr; *p; ++p) {
        free(*p);
    }
    free(arr);
}

static char *dupJStringUtf8(JNIEnv *env, jstring js)
{
    if (!js) return NULL;
    const char *utf = env->GetStringUTFChars(js, NULL);
    if (!utf) return NULL;
    char *copy = strdup(utf);
    env->ReleaseStringUTFChars(js, utf);
    return copy;
}

static bool envKeyMatches(const char *entry, const char *key, size_t keyLen)
{
    return strncmp(entry, key, keyLen) == 0 && entry[keyLen] == '=';
}

/* Build merged environ array in parent before fork() so child stays async-signal-safe. */
static char **buildMergedEnv(char *const overrides[])
{
    size_t baseCount = 0;
    if (environ) {
        while (environ[baseCount]) ++baseCount;
    }
    size_t ovCount = 0;
    if (overrides) {
        while (overrides[ovCount]) ++ovCount;
    }
    char **merged = (char **)calloc(baseCount + ovCount + 1, sizeof(char *));
    if (!merged) return NULL;

    size_t out = 0;
    for (size_t i = 0; i < baseCount; ++i) {
        const char *eq = strchr(environ[i], '=');
        bool shadowed = false;
        if (eq && overrides) {
            size_t keyLen = (size_t)(eq - environ[i]);
            for (size_t j = 0; j < ovCount; ++j) {
                if (envKeyMatches(overrides[j], environ[i], keyLen)) {
                    shadowed = true;
                    break;
                }
            }
        }
        if (!shadowed) {
            merged[out] = strdup(environ[i]);
            if (!merged[out]) {
                freeStringArray(merged);
                return NULL;
            }
            ++out;
        }
    }
    for (size_t j = 0; j < ovCount; ++j) {
        if (!strchr(overrides[j], '=')) continue;
        merged[out] = strdup(overrides[j]);
        if (!merged[out]) {
            freeStringArray(merged);
            return NULL;
        }
        ++out;
    }
    merged[out] = NULL;
    return merged;
}

static int create_subprocess(JNIEnv *env, const char *cmd, char *const argv[], char *const envp[], int masterFd)
{
    char devname[64];

    if (!cmd || cmd[0] == '\0') {
        throwIOException(env, EINVAL, "empty command");
        return -1;
    }
    if (fcntl(masterFd, F_SETFD, FD_CLOEXEC) == -1) {
        throwIOException(env, errno, "fcntl FD_CLOEXEC failed");
        return -1;
    }

    if (unlockpt(masterFd) != 0) {
        throwIOException(env, errno, "trouble with /dev/ptmx");
        return -1;
    }
    memset(devname, 0, sizeof(devname));
    errno = 0;
    int ptsResult = ptsname_r(masterFd, devname, sizeof(devname));
    if (ptsResult && errno) {
        throwIOException(env, errno, "ptsname_r returned error");
        return -1;
    }

    // Prepare properties_fd, maxFd, and merged environ before fork() (async-signal-safe).
    int properties_fd = -1;
    const char *properties_fd_string = getenv("ANDROID_PROPERTY_WORKSPACE");
    if (properties_fd_string != NULL) {
        properties_fd = atoi(properties_fd_string);
    }
    int maxFd = 1024;
    struct rlimit rl;
    if (getrlimit(RLIMIT_NOFILE, &rl) == 0 && rl.rlim_cur > 0 && rl.rlim_cur < 65536) {
        maxFd = (int)rl.rlim_cur;
    }
    char **mergedEnv = buildMergedEnv(envp);
    if (!mergedEnv) {
        throwOutOfMemoryError(env, "Couldn't allocate merged environment");
        return -1;
    }

    pid_t pid = fork();
    if (pid < 0) {
        int saved = errno;
        freeStringArray(mergedEnv);
        throwIOException(env, saved, "fork failed");
        return -1;
    }

    if (pid == 0) {
        // Async-signal-safe path only in child.
        if (setsid() == -1) {
            _exit(127);
        }

        int pts = open(devname, O_RDWR);
        if (pts < 0) {
            _exit(127);
        }

        (void)ioctl(pts, TIOCSCTTY, 0);

        if (dup2(pts, STDIN_FILENO) == -1 ||
            dup2(pts, STDOUT_FILENO) == -1 ||
            dup2(pts, STDERR_FILENO) == -1) {
            _exit(127);
        }

        for (int fd = STDERR_FILENO + 1; fd < maxFd; ++fd) {
            if (fd != properties_fd) {
                close(fd);
            }
        }

        execve(cmd, argv, mergedEnv);
        _exit(127);
    }

    freeStringArray(mergedEnv);
    return (int)pid;
}

extern "C" {

JNIEXPORT void JNICALL Java_com_cikuya_terminal_TermExec_sendSignal(JNIEnv *env, jclass clazz,
    jint procId, jint signal)
{
    (void)env;
    (void)clazz;
    // Allow negative PIDs only for valid process groups (procId < -1), never 0 or -1.
    if (procId == 0 || procId == -1) {
        return;
    }
    kill(procId, signal);
}

JNIEXPORT jint JNICALL Java_com_cikuya_terminal_TermExec_waitFor(JNIEnv *env, jclass clazz, jint procId)
{
    (void)env;
    (void)clazz;
    if (procId <= 0) {
        return -1;
    }
    int status = 0;
    pid_t res;
    do {
        res = waitpid(procId, &status, 0);
    } while (res == -1 && errno == EINTR);
    if (res == -1) {
        return -1;
    }
    if (WIFEXITED(status)) {
        return WEXITSTATUS(status);
    }
    if (WIFSIGNALED(status)) {
        return 128 + WTERMSIG(status);
    }
    return 0;
}

JNIEXPORT jint JNICALL Java_com_cikuya_terminal_TermExec_createSubprocessInternal(JNIEnv *env, jclass clazz,
    jstring cmd, jobjectArray args, jobjectArray envVars, jint masterFd)
{
    (void)clazz;
    char *cmd_8 = dupJStringUtf8(env, cmd);
    if (!cmd_8) {
        throwOutOfMemoryError(env, "Couldn't read command string");
        return 0;
    }

    jsize argc = args ? env->GetArrayLength(args) : 0;
    char **argv = (char **)calloc((size_t)(argc > 0 ? argc : 1) + 1, sizeof(char *));
    if (!argv) {
        free(cmd_8);
        throwOutOfMemoryError(env, "Couldn't allocate argv array");
        return 0;
    }
    if (argc > 0) {
        for (jsize i = 0; i < argc; ++i) {
            jstring arg = reinterpret_cast<jstring>(env->GetObjectArrayElement(args, i));
            argv[i] = dupJStringUtf8(env, arg);
            if (arg) env->DeleteLocalRef(arg);
            if (!argv[i]) {
                freeStringArray(argv);
                free(cmd_8);
                throwOutOfMemoryError(env, "Couldn't get argument from array");
                return 0;
            }
        }
    } else {
        argv[0] = strdup(cmd_8);
        if (!argv[0]) {
            freeStringArray(argv);
            free(cmd_8);
            throwOutOfMemoryError(env, "Couldn't copy argv[0]");
            return 0;
        }
    }

    jsize envc = envVars ? env->GetArrayLength(envVars) : 0;
    char **envp = NULL;
    if (envc > 0) {
        envp = (char **)calloc((size_t)envc + 1, sizeof(char *));
        if (!envp) {
            freeStringArray(argv);
            free(cmd_8);
            throwOutOfMemoryError(env, "Couldn't allocate envp array");
            return 0;
        }
        for (jsize i = 0; i < envc; ++i) {
            jstring var = reinterpret_cast<jstring>(env->GetObjectArrayElement(envVars, i));
            envp[i] = dupJStringUtf8(env, var);
            if (var) env->DeleteLocalRef(var);
            if (!envp[i]) {
                freeStringArray(envp);
                freeStringArray(argv);
                free(cmd_8);
                throwOutOfMemoryError(env, "Couldn't get env var from array");
                return 0;
            }
        }
    }

    int ptm = create_subprocess(env, cmd_8, argv, envp, masterFd);

    freeStringArray(argv);
    freeStringArray(envp);
    free(cmd_8);

    return ptm;
}

}

/*
 * Copyright (C) 2007, 2008 The Android Open Source Project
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

#include "common.h"

#define LOG_TAG "Exec"

#include <sys/types.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <errno.h>
#include <fcntl.h>
#include <stdlib.h>
#include <unistd.h>
#include <termios.h>
#include <signal.h>

#include "termExec.h"

static unsigned short clampU16(jint v)
{
    if (v < 0) return 0;
    if (v > 65535) return 65535;
    return (unsigned short)v;
}

static void throwIO(JNIEnv *env, const char *msg)
{
    jclass ex = env->FindClass("java/io/IOException");
    if (ex) {
        env->ThrowNew(ex, msg);
    }
}

static void android_os_Exec_setPtyWindowSize(JNIEnv *env, jobject clazz,
    jint fd, jint row, jint col, jint xpixel, jint ypixel)
{
    (void)clazz;
    struct winsize sz;

    sz.ws_row = clampU16(row);
    sz.ws_col = clampU16(col);
    sz.ws_xpixel = clampU16(xpixel);
    sz.ws_ypixel = clampU16(ypixel);

    if (ioctl(fd, TIOCSWINSZ, &sz) == -1)
        throwIO(env, "Failed to issue TIOCSWINSZ ioctl");
}

// tcgetattr /tcsetattr are not part of Bionic at API level 4. Here's a compatible version.

static __inline__ int my_tcgetattr(int fd, struct termios *s)
{
    return ioctl(fd, TCGETS, s);
}

static __inline__ int my_tcsetattr(int fd, const struct termios *s)
{
    return ioctl(fd, TCSETS, (void *)s);
}

static void android_os_Exec_setPtyUTF8Mode(JNIEnv *env, jobject clazz, jint fd, jboolean utf8Mode)
{
    (void)clazz;
    struct termios tios;

    if (my_tcgetattr(fd, &tios) != 0) {
        throwIO(env, "Failed to get terminal attributes");
        return;
    }

    if (utf8Mode) {
        tios.c_iflag |= IUTF8;
    } else {
        tios.c_iflag &= ~IUTF8;
    }

    if (my_tcsetattr(fd, &tios) != 0)
        throwIO(env, "Failed to set terminal UTF-8 mode");
}

static const char *classPathName = "com/cikuya/terminal/Exec";
static JNINativeMethod method_table[] = {
    { "setPtyWindowSizeInternal", "(IIIII)V",
        (void*) android_os_Exec_setPtyWindowSize},
    { "setPtyUTF8ModeInternal", "(IZ)V",
        (void*) android_os_Exec_setPtyUTF8Mode}
};

int init_Exec(JNIEnv *env) {
    if (!registerNativeMethods(env, classPathName, method_table,
                 sizeof(method_table) / sizeof(method_table[0]))) {
        return JNI_FALSE;
    }

    return JNI_TRUE;
}

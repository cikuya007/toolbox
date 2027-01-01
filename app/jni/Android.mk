LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := cikuya-term
LOCAL_SRC_FILES := term/common.cpp term/termExec.cpp term/fileCompat.cpp
LOCAL_C_INCLUDES := $(LOCAL_PATH)/term
LOCAL_LDLIBS := -llog
LOCAL_LDFLAGS += -Wl,-z,max-page-size=16384
LOCAL_CPPFLAGS += -Wall -Wextra -Werror=format-security -fno-rtti -fno-exceptions
include $(BUILD_SHARED_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := cikuya-termexec
LOCAL_SRC_FILES := libtermexec/process.cpp
LOCAL_C_INCLUDES := $(LOCAL_PATH)/libtermexec
LOCAL_LDLIBS := -llog
LOCAL_LDFLAGS += -Wl,-z,max-page-size=16384
LOCAL_CPPFLAGS += -Wall -Wextra -Werror=format-security -fno-rtti -fno-exceptions
include $(BUILD_SHARED_LIBRARY)

#ifndef VIRTUALM_PROCESSEXECHOOK_H
#define VIRTUALM_PROCESSEXECHOOK_H

#include <jni.h>

class ProcessExecHook {
public:
    static void init(JNIEnv *env);
};

#endif

#include <jni.h>

extern "C" {
JNIEXPORT jint JNICALL Java_dev_rikumi_flymemod_StackedRecentsGeometry_nativeVersion(
        JNIEnv*, jclass);
JNIEXPORT jfloatArray JNICALL Java_dev_rikumi_flymemod_StackedRecentsGeometry_nativeProject(
        JNIEnv*, jclass, jfloat, jfloat, jfloat, jfloat);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM*, void*) {
    return JNI_VERSION_1_6;
}

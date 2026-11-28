#include <jni.h>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>
#include "3p_core.h"

extern "C" {

JNIEXPORT jlongArray JNICALL
Java_com_threep_compressor_Native3P_compressFile(
    JNIEnv* env, jobject, jstring jInPath, jstring jOutPath, jint threads
) {
    const char* inPath = env->GetStringUTFChars(jInPath, nullptr);
    const char* outPath = env->GetStringUTFChars(jOutPath, nullptr);

    uint64_t origSize = 0, compSize = 0;
    int mode = 0;
    int rc = compress_file_3p(inPath, outPath, &origSize, &compSize, &mode, static_cast<int>(threads));

    env->ReleaseStringUTFChars(jInPath, inPath);
    env->ReleaseStringUTFChars(jOutPath, outPath);

    jlongArray res = env->NewLongArray(4);
    jlong vals[4] = { static_cast<jlong>(rc), static_cast<jlong>(origSize), static_cast<jlong>(compSize), static_cast<jlong>(mode) };
    env->SetLongArrayRegion(res, 0, 4, vals);
    return res;
}

JNIEXPORT jint JNICALL
Java_com_threep_compressor_Native3P_decompressFile(
    JNIEnv* env, jobject, jstring jArchivePath, jstring jOutPath
) {
    const char* archivePath = env->GetStringUTFChars(jArchivePath, nullptr);
    const char* outPath = env->GetStringUTFChars(jOutPath, nullptr);
    int rc = decompress_file_3p(archivePath, outPath);
    env->ReleaseStringUTFChars(jArchivePath, archivePath);
    env->ReleaseStringUTFChars(jOutPath, outPath);
    return static_cast<jint>(rc);
}

JNIEXPORT jboolean JNICALL
Java_com_threep_compressor_Native3P_verifyRoundtrip(
    JNIEnv* env, jobject, jstring jArchivePath, jstring jOrigPath
) {
    const char* archivePath = env->GetStringUTFChars(jArchivePath, nullptr);
    const char* origPath = jOrigPath ? env->GetStringUTFChars(jOrigPath, nullptr) : nullptr;
    int ok = verify_roundtrip_3p(archivePath, origPath);
    env->ReleaseStringUTFChars(jArchivePath, archivePath);
    if (origPath) env->ReleaseStringUTFChars(jOrigPath, origPath);
    return ok == 1 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_threep_compressor_Native3P_peekMetadata(
    JNIEnv* env, jobject, jstring jArchivePath
) {
    const char* archivePath = env->GetStringUTFChars(jArchivePath, nullptr);
    uint64_t origSize = 0, compSize = 0;
    char ext[36] = {0};
    int mode = 0;
    int rc = peek_3p_metadata(archivePath, &origSize, &compSize, ext, &mode);
    env->ReleaseStringUTFChars(jArchivePath, archivePath);
    if (rc != 0) return nullptr;

    std::string out = std::to_string(origSize) + "|" + std::to_string(compSize) + "|" + std::string(ext) + "|" + std::to_string(mode);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jlong JNICALL
Java_com_threep_compressor_Native3P_openStream(
    JNIEnv* env, jobject, jstring jArchivePath
) {
    const char* archivePath = env->GetStringUTFChars(jArchivePath, nullptr);
    uint64_t origSize = 0;
    char ext[36] = {0};
    int mode = 0;
    void* h = open_3p_stream(archivePath, &origSize, ext, &mode);
    env->ReleaseStringUTFChars(jArchivePath, archivePath);
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT jint JNICALL
Java_com_threep_compressor_Native3P_readStream(
    JNIEnv* env, jobject, jlong handle, jlong offset, jbyteArray jBuf, jint bufOffset, jint size
) {
    if (handle == 0 || size <= 0) return 0;
    std::vector<uint8_t> tmp(static_cast<size_t>(size));
    int64_t got = read_3p_stream(reinterpret_cast<void*>(handle), static_cast<uint64_t>(offset), tmp.data(), static_cast<uint64_t>(size));
    if (got > 0) {
        env->SetByteArrayRegion(jBuf, bufOffset, static_cast<jsize>(got), reinterpret_cast<const jbyte*>(tmp.data()));
    }
    return static_cast<jint>(got);
}

JNIEXPORT void JNICALL
Java_com_threep_compressor_Native3P_closeStream(
    JNIEnv*, jobject, jlong handle
) {
    if (handle != 0) {
        close_3p_stream(reinterpret_cast<void*>(handle));
    }
}

} // extern "C"

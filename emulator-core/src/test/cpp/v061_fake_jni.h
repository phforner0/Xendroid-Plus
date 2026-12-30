// The part of JNI http_client_android.cc uses, over a Java side that is
// XLiveHttpBridge on a network where no request is ever answered: each one ends
// when its dispatcher cancels it, or by its own timeout. A cancel doesn't see
// the requests that haven't got to the dispatcher yet, like OkHttp's.
#ifndef V061_FAKE_JNI_H_
#define V061_FAKE_JNI_H_

#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>

struct FakeJavaNetwork {
  static constexpr std::chrono::seconds kRequestTimeout{5};

  std::mutex mutex;
  std::condition_variable changed;
  // Requests that got into the bridge, now and ever.
  int inside = 0;
  int started = 0;
  int cancels = 0;
  // How long a request takes from there to the dispatcher.
  std::chrono::milliseconds time_to_dispatcher{0};

  void Request() {
    std::unique_lock<std::mutex> lock(mutex);
    ++inside;
    ++started;
    changed.notify_all();
    if (time_to_dispatcher.count()) {
      const auto at = std::chrono::steady_clock::now() + time_to_dispatcher;
      while (changed.wait_until(lock, at) != std::cv_status::timeout) {
      }
    }
    const int cancels_before = cancels;
    changed.wait_for(lock, kRequestTimeout,
                     [&] { return cancels != cancels_before; });
    --inside;
    changed.notify_all();
  }
  void CancelAll() {
    std::lock_guard<std::mutex> lock(mutex);
    ++cancels;
    changed.notify_all();
  }
};
inline FakeJavaNetwork fake_java_network;

struct _jobject {};
using jobject = _jobject*;
using jclass = jobject;
using jstring = jobject;
using jbyteArray = jobject;
using jobjectArray = jobject;
struct _jmethodID {
  std::string name;
};
using jmethodID = _jmethodID*;
using jfieldID = _jobject*;
using jint = int32_t;
using jsize = int32_t;
using jbyte = int8_t;
using jchar = uint16_t;
using jboolean = uint8_t;

#define JNI_VERSION_1_6 0x00010006
#define JNI_OK 0
#define JNI_EDETACHED (-2)
#define JNI_TRUE 1

struct JNIEnv {
  static jobject Object() {
    static _jobject object;
    return &object;
  }

  jclass FindClass(const char*) { return Object(); }
  jobject NewGlobalRef(jobject object) { return object; }
  void DeleteGlobalRef(jobject) {}
  void DeleteLocalRef(jobject) {}
  jint PushLocalFrame(jint) { return JNI_OK; }
  jobject PopLocalFrame(jobject) { return nullptr; }
  bool ExceptionCheck() { return false; }
  void ExceptionClear() {}
  jmethodID GetStaticMethodID(jclass, const char* name, const char*) {
    return new _jmethodID{name};
  }
  jfieldID GetFieldID(jclass, const char*, const char*) { return Object(); }

  jstring NewString(const jchar*, jsize) { return Object(); }
  const jchar* GetStringChars(jstring, jboolean*) { return nullptr; }
  jsize GetStringLength(jstring) { return 0; }
  void ReleaseStringChars(jstring, const jchar*) {}
  jbyteArray NewByteArray(jsize) { return Object(); }
  jobjectArray NewObjectArray(jsize, jclass, jobject) { return Object(); }
  jsize GetArrayLength(jobject) { return 0; }
  void GetByteArrayRegion(jbyteArray, jsize, jsize, jbyte*) {}
  void SetByteArrayRegion(jbyteArray, jsize, jsize, const jbyte*) {}
  jobject GetObjectArrayElement(jobjectArray, jsize) { return nullptr; }
  void SetObjectArrayElement(jobjectArray, jsize, jobject) {}
  jint GetIntField(jobject, jfieldID) { return 0; }
  jobject GetObjectField(jobject, jfieldID) { return nullptr; }

  jobject CallStaticObjectMethod(jclass, jmethodID, ...) {
    fake_java_network.Request();
    return nullptr;
  }
  jboolean CallStaticBooleanMethod(jclass, jmethodID, ...) {
    fake_java_network.Request();
    return 0;
  }
  void CallStaticVoidMethod(jclass, jmethodID method, ...) {
    if (method->name == "cancelAll") {
      fake_java_network.CancelAll();
    }
  }
};

struct JavaVMAttachArgs {
  jint version;
  const char* name;
  jobject group;
};

struct JavaVM {
  JNIEnv env;
  jint GetEnv(void** out, jint) {
    *out = &env;
    return JNI_OK;
  }
  jint AttachCurrentThread(JNIEnv** out, void*) {
    *out = &env;
    return JNI_OK;
  }
  jint DetachCurrentThread() { return JNI_OK; }
};

#endif  // V061_FAKE_JNI_H_

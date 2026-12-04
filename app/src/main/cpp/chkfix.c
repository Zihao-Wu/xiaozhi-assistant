// Android 6 (API 23) 兼容垫片。
//
// sherpa-onnx v2.0.3 内置的 libonnxruntime.so 是用较新的 NDK 编译的，动态依赖
// bionic 在 API 24 才加入的 FORTIFY 检查函数：
//     __write_chk, __fwrite_chk
// 在 API 23 上 dlopen 会直接失败：
//     dlopen failed: cannot locate symbol "__write_chk" referenced by base.apk
// 这台设备是 Redmi Pro / Android 6.0，正好卡在门槛下。
//
// 这里按 bionic 的语义补上同名符号（转发到真正的 write/fwrite，不做额外的越界检查），
// 让 ORT 能正常加载。__gcov_* 是覆盖率统计用的弱依赖，空实现即可。
//
// 编译（产物直接放 jniLibs，不参与 gradle 的 cmake 构建）：
//   $NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android21-clang \
//       -shared -fPIC -O2 -o app/src/main/jniLibs/arm64-v8a/libchkfix.so \
//       app/src/main/cpp/chkfix.c
//   $NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/armv7a-linux-androideabi21-clang \
//       -shared -fPIC -O2 -o app/src/main/jniLibs/armeabi-v7a/libchkfix.so \
//       app/src/main/cpp/chkfix.c
//
// 加载顺序（见 SherpaOnnx.kt）：先 System.loadLibrary("chkfix")，再加载 sherpa-onnx-jni。

#include <stdio.h>
#include <unistd.h>

__attribute__((visibility("default")))
ssize_t __write_chk(int fd, const void *buf, size_t count, size_t buf_size) {
    (void) buf_size;
    return write(fd, buf, count);
}

__attribute__((visibility("default")))
size_t __fwrite_chk(const void *ptr, size_t size, size_t nmemb, FILE *stream, size_t buf_size) {
    (void) buf_size;
    return fwrite(ptr, size, nmemb, stream);
}

__attribute__((visibility("default")))
void __gcov_dump(void) {}

__attribute__((visibility("default")))
void __gcov_flush(void) {}

# Libreria nativa

`voce_whisper.c` è il ponte JNI tra `it.voce.Whisper` e whisper.cpp. Per rigenerare `libvocewhisper.so` (NDK r27, CMake ≥ 3.22):

```bash
git clone --depth 1 https://github.com/ggml-org/whisper.cpp
NDK=$ANDROID_HOME/ndk/27.2.12479018
cmake -S whisper.cpp -B build-android -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33 -DCMAKE_BUILD_TYPE=Release \
  -DBUILD_SHARED_LIBS=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=OFF \
  -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16+i8mm \
  -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_EXAMPLES=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON
cmake --build build-android -j

TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
$TC/aarch64-linux-android33-clang -c -O2 -fPIC -Iwhisper.cpp/include -Iwhisper.cpp/ggml/include voce_whisper.c -o vw.o
$TC/aarch64-linux-android33-clang++ -shared -fPIC -o ../src/main/jniLibs/arm64-v8a/libvocewhisper.so vw.o \
  build-android/src/libwhisper.a build-android/ggml/src/libggml.a build-android/ggml/src/libggml-cpu.a build-android/ggml/src/libggml-base.a \
  -static-libstdc++ -llog -lm -Wl,--gc-sections -Wl,-z,max-page-size=16384 -s
```

Il modello q8_0 si ottiene da `ggml-large-v3-turbo.bin` con `whisper-quantize modello.bin uscita.bin q8_0`.

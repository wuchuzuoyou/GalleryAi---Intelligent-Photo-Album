cmake_minimum_required(VERSION 3.22.1)
project(hncsraw C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# ---- libjpeg-turbo（NDK 预编译静态库，见 thirdparty/jpegbuild/；禁 SIMD）----
# 上游 CMakeLists 拒绝 add_subdirectory，故在工程外独立构建后以 imported 接入。
add_library(jpeg STATIC IMPORTED)
set_target_properties(jpeg PROPERTIES
        IMPORTED_LOCATION ${CMAKE_SOURCE_DIR}/thirdparty/jpegbuild/libjpeg.a)
include_directories(${CMAKE_SOURCE_DIR}/thirdparty/libjpeg-turbo/src
                    ${CMAKE_SOURCE_DIR}/thirdparty/jpegbuild)

# ---- LibRaw 0.22.1 @ b860248（与 rawpy 0.27.1 打包源码同 commit）----
# 参照 LibRaw-cmake 配方：src/*.cpp 全量、排除 *_ph.cpp 桩、单线程宏。
set(LIBRAW_DIR thirdparty/LibRaw)
file(GLOB_RECURSE LIBRAW_SRCS CONFIGURE_DEPENDS "${LIBRAW_DIR}/src/*.cpp")
list(FILTER LIBRAW_SRCS EXCLUDE REGEX "_ph\\.cpp$")
add_library(raw STATIC ${LIBRAW_SRCS})
target_compile_definitions(raw PRIVATE LIBRAW_NOTHREADS USE_JPEG USE_JPEG8 USE_ZLIB)
target_include_directories(raw PUBLIC ${LIBRAW_DIR})
find_package(ZLIB REQUIRED)
target_link_libraries(raw PUBLIC jpeg ZLIB::ZLIB log)

# ---- JNI ----
add_library(hncsraw SHARED hncsraw.cpp)
target_compile_options(hncsraw PRIVATE -O3)
target_link_libraries(hncsraw raw jnigraphics)

# ---- JTL 显影原生加速桥接（XNNPACK ORT + NEON 热路径）----
add_library(jtlfast SHARED jtlfast.cpp)
target_compile_options(jtlfast PRIVATE -O3)
target_link_libraries(jtlfast dl log)

# v4.6.0：M9 端上渲染引擎（m9core）与 SpektraLab 胶片模拟（spektra_jni）已整体移除。
# 两者都只服务单一 UI 入口，却各带一份重量级依赖：m9core 重复链入 LibRaw+jpeg（APK +~1.2MB
# 且 84MB ONNX 资产只能靠 assets 打包），spektra_jni 的源码路径指向工程外的 F:/HNCS
# （换机/换盘即编译失败）。保留的 native 目标只有 HNCS（libhncsraw）。

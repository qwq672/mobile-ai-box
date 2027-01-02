cmake_minimum_required(VERSION 3.22.1)
project(aibox LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)

option(AIBOX_VULKAN  "Enable Vulkan backend"   ON)
option(AIBOX_OPENCL  "Enable OpenCL backend"  ON)
option(AIBOX_NPU     "Enable Hexagon NPU"     OFF)

if(AIBOX_NPU)
    # ggml-hexagon 走 FastRPC + 自建 HTP skel，不依赖 QNN SDK；
    # 但 HEXAGON_SDK_ROOT 是硬性要求（hexagon-clang / QAIC / IDL / FastRPC 头与库）。
    if(NOT DEFINED ENV{HEXAGON_SDK_ROOT})
        message(WARNING
            "AIBOX_NPU=ON 但未检测到 HEXAGON_SDK_ROOT。ggml-hexagon 不需要 QNN SDK，"
            "但必须安装 Hexagon SDK（含 HEXAGON_TOOLS_ROOT，通常由 hexagon_sdk.json 自动解析）。")
    endif()
    # 注意：上游的 HEXAGON_HTP_CERT 签名只在 Windows 构建时生效（signtool 生成 .cat），
    # Android/Linux 构建不会签名 skel。零售机是否允许加载未签名 PD 取决于设备的
    # FastRPC 策略（unsigned PD），不是这里能开关的。
    message(STATUS "AIBOX_NPU=ON: 启用 ggml-hexagon（仅部分高通 SoC 可用，skel 需放到 assets/hexagon/）")
endif()

# Vulkan header version mismatch fix: NDK 26.1 headers are v365, but environment has v366.
# Disable the static_assert in vulkan.hpp so ggml-vulkan.cpp compiles.
# MUST be set BEFORE add_subdirectory(llama.cpp) to affect ggml-vulkan target.
add_compile_definitions(VULKAN_HPP_NO_VERSION_CHECK)

if(EXISTS /usr/local/share/cmake/SPIRV-Headers/SPIRV-HeadersConfig.cmake)
    set(SPIRV-Headers_DIR /usr/local/share/cmake/SPIRV-Headers CACHE PATH "" FORCE)
endif()

set(LLAMA_DIR ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp)

if(EXISTS ${LLAMA_DIR}/CMakeLists.txt)
    set(GGML_VULKAN   ${AIBOX_VULKAN} CACHE BOOL "" FORCE)
    # OpenCL: 只在有库时启用，否则跳过（运行时 dlopen）
    find_library(OPENCL_LIB OpenCL)
    if(OPENCL_LIB)
        set(GGML_OPENCL ON CACHE BOOL "" FORCE)
    else()
        set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
        message(STATUS "OpenCL library not found, ggml-opencl will not be compiled (runtime dlopen still works)")
    endif()
    set(GGML_HEXAGON  ${AIBOX_NPU}    CACHE BOOL "" FORCE)
    set(GGML_OPENBLAS OFF CACHE BOOL "" FORCE)

    # ===== v28 推理后端关键优化 =====
    # 1) GGML_BACKEND_DL + GGML_CPU_ALL_VARIANTS: 交叉编译默认 GGML_NATIVE=OFF 且未设
    #    GGML_CPU_ARM_ARCH 时，上游 CMake 对 ARM 没有兜底 -march，会编成纯 ARMv8.0
    #    （无 dotprod / 无 i8mm，量化矩阵乘只能走最慢的基础 NEON）。开启全部 ARM 变体后，
    #    native 运行时按 ggml_backend_score() 选择当前 SoC 支持的最快指令集库。
    # 2) GGML_OPENMP=OFF: 手机端 OpenMP 线程池跨大小核迁移、自旋耗电，且抢占自建
    #    大核线程池（ggml_threadpool）的 CPU。改用 llama 原生非 OpenMP 线程池 + 绑核。
    set(GGML_NATIVE          OFF CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL      ON  CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
    set(GGML_OPENMP          OFF CACHE BOOL "" FORCE)
    set(BUILD_SHARED_LIBS    ON  CACHE BOOL "" FORCE)

    set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
    # libmtmd：多模态（视觉/音频）投影器支持。开启后 llama.cpp 顶层会 add_subdirectory(tools/mtmd)，
    # 产出 mtmd 库目标（不构建 CLI）；aibox 链接它用于 mmproj 视觉编码（见 native_bridge.cpp）。
    set(LLAMA_BUILD_MTMD     ON  CACHE BOOL "" FORCE)
    add_subdirectory(${LLAMA_DIR} llama_build EXCLUDE_FROM_ALL)
else()
    message(FATAL_ERROR "llama.cpp not found at ${LLAMA_DIR}")
endif()

# 原生 Jinja 模板渲染（minja）：直接用模型 GGUF 内嵌 Jinja 模板渲染 tools / tool_calls / enable_thinking，
# 与 llama-server / PocketPal 的模板行为一致；源文件来自已 pin 的 llama.cpp common 目录，不引入外部依赖。
set(AIBOX_JINJA_SOURCES "")
if(EXISTS ${LLAMA_DIR}/common/jinja/runtime.cpp)
    set(AIBOX_JINJA_SOURCES
        ${LLAMA_DIR}/common/jinja/lexer.cpp
        ${LLAMA_DIR}/common/jinja/parser.cpp
        ${LLAMA_DIR}/common/jinja/runtime.cpp
        ${LLAMA_DIR}/common/jinja/string.cpp
        ${LLAMA_DIR}/common/jinja/value.cpp
        ${LLAMA_DIR}/common/jinja/caps.cpp
        ${LLAMA_DIR}/common/json.cpp
        ${LLAMA_DIR}/common/unicode.cpp
    )
endif()

add_library(aibox SHARED
    native_bridge.cpp
    aibox_jinja.cpp
    ${AIBOX_JINJA_SOURCES}
    bridge.cpp
    memory_pool.cpp
    thermals.cpp
    crash/crash_handler.cpp
)

target_include_directories(aibox PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${LLAMA_DIR}/common
    ${LLAMA_DIR}/include
    ${LLAMA_DIR}/ggml/include
    ${LLAMA_DIR}/tools/mtmd
)

target_link_libraries(aibox PRIVATE llama ggml)
if(TARGET mtmd)
    target_link_libraries(aibox PRIVATE mtmd)
    target_compile_definitions(aibox PRIVATE AIBOX_MTMD=1)
endif()

if(AIBOX_NPU)
    target_compile_definitions(aibox PRIVATE POCKET_NPU=1)
endif()

if(AIBOX_VULKAN)
    find_library(VULKAN_LIB vulkan REQUIRED)
    target_link_libraries(aibox PRIVATE ${VULKAN_LIB})
    target_compile_definitions(aibox PRIVATE POCKET_VULKAN=1)
    target_compile_definitions(aibox PRIVATE VULKAN_HPP_NO_VERSION_CHECK)
    set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -DVULKAN_HPP_NO_VERSION_CHECK" CACHE STRING "" FORCE)
endif()

# OpenCL: 运行时 dlopen，编译时只需要定义宏
# 在 Android 设备上 libOpenCL.so 由 GPU 驱动提供
target_compile_definitions(aibox PRIVATE POCKET_OPENCL=1)
if(NOT DEFINED AIBOX_VERSION_NAME)
    set(AIBOX_VERSION_NAME "dev")
endif()
target_compile_definitions(aibox PRIVATE AIBOX_VERSION_NAME="${AIBOX_VERSION_NAME}")

find_library(LOG_LIB log REQUIRED)
find_library(ANDROID_LIB android REQUIRED)
target_link_libraries(aibox PRIVATE ${LOG_LIB} ${ANDROID_LIB})

target_compile_options(aibox PRIVATE
    -Ofast -fvisibility=hidden -fvisibility-inlines-hidden
    -ffunction-sections -fdata-sections
)
target_link_options(aibox PRIVATE
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-s
)

# ============================================================
# 模块加载器 JNI (独立库,不依赖 llama.cpp)
# - libaibox_module_loader.so
# - 提供 dlopen/dlclose/dlerror 的 JNI 包装,供 NativeLibLoader 调用
# - 独立 CMake target,不影响 aibox 主库构建
# ============================================================
add_library(aibox_module_loader SHARED
    module_loader_jni.cpp
)

target_include_directories(aibox_module_loader PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)

# 仅链接 libdl + liblog
find_library(LOG_LIB_ML log REQUIRED)
target_link_libraries(aibox_module_loader PRIVATE ${LOG_LIB_ML} dl)

target_compile_options(aibox_module_loader PRIVATE
    -Os -fvisibility=hidden -ffunction-sections -fdata-sections
)
target_link_options(aibox_module_loader PRIVATE
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-s
)

# ============================================================
# sd.cpp 生图推理框架 JNI (独立库,不依赖 llama.cpp)
# - libaibox_sdcpp.so
# - 阶段一: 稳定 JNI 接口 + stub 实现,可编译可加载
# - 阶段二: add_subdirectory(sd.cpp) 引入真实引擎,替换 stub 内部实现
# ============================================================
add_library(aibox_sdcpp SHARED
    sdcpp_bridge.cpp
)
target_include_directories(aibox_sdcpp PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)
find_library(LOG_LIB_SD log REQUIRED)
target_link_libraries(aibox_sdcpp PRIVATE ${LOG_LIB_SD})
target_compile_options(aibox_sdcpp PRIVATE
    -Os -fvisibility=hidden -ffunction-sections -fdata-sections
)
target_link_options(aibox_sdcpp PRIVATE
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-s
)

# ============================================================
# QNN / Genie AOT 推理桥 (独立库 libaibox_qnn.so)
# - 运行时 dlopen 用户按需下载/导入的 QAIRT 库，编译期零专有依赖
# - 不打包任何 Qualcomm .so / 头文件进 APK
# ============================================================
add_library(aibox_qnn SHARED
    qnn/qnn_bridge.cpp
)
target_include_directories(aibox_qnn PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/qnn
)
target_link_libraries(aibox_qnn PRIVATE ${LOG_LIB} dl)
target_compile_options(aibox_qnn PRIVATE
    -O3 -fvisibility=hidden -fvisibility-inlines-hidden -ffunction-sections -fdata-sections
)
target_link_options(aibox_qnn PRIVATE
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-s
)

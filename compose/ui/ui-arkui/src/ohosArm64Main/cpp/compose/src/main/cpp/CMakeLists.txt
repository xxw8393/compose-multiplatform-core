# the minimum version of CMake.
cmake_minimum_required(VERSION 3.5.0)
project(compose_arkui_utils)

if(DEFINED INCLUDE_DIRS)
    foreach(include_path ${INCLUDE_DIRS})
        include_directories(${include_path})
    endforeach()
endif()

set(NATIVERENDER_ROOT_PATH ${CMAKE_CURRENT_SOURCE_DIR})

if(DEFINED PACKAGE_FIND_FILE)
    include(${PACKAGE_FIND_FILE})
endif()

add_definitions(-DDEBUG) # Add DEBUG definition
add_definitions(-std=c++17)

set(OHOS_ICU_CINTEROP_ROOT ${NATIVERENDER_ROOT_PATH}/../../../../../cinterop)
set(OHOS_ICU_CINTEROP_INCLUDE ${OHOS_ICU_CINTEROP_ROOT}/include)
set(OHOS_ICU_SHIM_CPP ${OHOS_ICU_CINTEROP_ROOT}/ohos_icu_shim.cpp)

include_directories(${NATIVERENDER_ROOT_PATH}
                    ${NATIVERENDER_ROOT_PATH}/include)

file(
GLOB_RECURSE SOURCES
${NATIVERENDER_ROOT_PATH}/compose/*
)

find_library(
    # Sets the name of the path variable.
    EGL-lib
    EGL
)

find_library(
    # Sets the name of the path variable.
    GLES-lib
    GLESv3
)

find_library(
    # Sets the name of the path variable.
    libace-lib
    ace_ndk.z
)

find_library(
    # Sets the name of the path variable.
    hilog-lib
    hilog_ndk.z
)

find_library(
    # Sets the name of the path variable.
    libnapi-lib
    ace_napi.z
)

find_library(
    # Sets the name of the path variable.
    libuv-lib
    uv
)

find_library(libnative_vsync-lib native_vsync)
find_library(libhitrace-lib hitrace_ndk.z)
find_library(libqos-lib qos)

find_library(OHOS_IMAGE_SOURCE_LIB image_source)
# links pixelmap (GetNativeBuffer); fall back to pixelmap_ndk.z if absent.
find_library(OHOS_PIXELMAP_LIB pixelmap)
if(NOT OHOS_PIXELMAP_LIB)
    find_library(OHOS_PIXELMAP_LIB pixelmap_ndk.z)
endif()
find_library(OHOS_NATIVE_BUFFER_LIB native_buffer)
find_library(OHOS_HIAPPEVENT_LIB hiappevent_ndk.z)
if(NOT OHOS_HIAPPEVENT_LIB)
    find_library(OHOS_HIAPPEVENT_LIB hiappevent_ndk)
endif()

find_library(OHOS_ICU_LIB icu)

# ------------------------------------------------------------------------------
# compose_arkui_utils (static, existing)
# ------------------------------------------------------------------------------
add_library(ohos_icu_shim OBJECT ${OHOS_ICU_SHIM_CPP})
target_include_directories(ohos_icu_shim PRIVATE ${OHOS_ICU_CINTEROP_INCLUDE})

add_library(compose_arkui_utils STATIC
    # napi_init.cpp — DevEco demo; #if 0 reference only, not listed here.
    ${SOURCES}
    $<TARGET_OBJECTS:ohos_icu_shim>
)
target_link_libraries(compose_arkui_utils PUBLIC libace_napi.z.so)
target_link_libraries(compose_arkui_utils PUBLIC libdeviceinfo_ndk.z.so)
target_link_libraries(
    compose_arkui_utils PUBLIC
    ${EGL-lib}
    ${GLES-lib}
    ${hilog-lib}
    ${libace-lib}
    ${libnapi-lib}
    ${libuv-lib}
    ${OHOS_IMAGE_SOURCE_LIB}
    ${OHOS_PIXELMAP_LIB}
    ${OHOS_NATIVE_BUFFER_LIB}
    ${OHOS_HIAPPEVENT_LIB}
    ${libnative_vsync-lib}
    ${libqos-lib}
    ${OHOS_ICU_LIB}
)

# ------------------------------------------------------------------------------
# skikobridge (shared, merged from former subproject)
# ------------------------------------------------------------------------------
set(SKIKOBRIDGE_ROOT ${NATIVERENDER_ROOT_PATH}/skikobridge)
include_directories(${SKIKOBRIDGE_ROOT} ${SKIKOBRIDGE_ROOT}/include ${SKIKOBRIDGE_ROOT}/include/skikobridge ${SKIKOBRIDGE_ROOT}/src)

set(SKIKOBRIDGE_SOURCES
    ${SKIKOBRIDGE_ROOT}/napi_init.cpp
    ${SKIKOBRIDGE_ROOT}/CpfCmpVendorInfo.cpp
    ${SKIKOBRIDGE_ROOT}/src/ohosMain/event/SkikoBridgeTouchEvent.cpp
    ${SKIKOBRIDGE_ROOT}/src/ohosMain/dispatcher/ComposeDispatcher.cpp
    ${SKIKOBRIDGE_ROOT}/src/ohosMain/dispatcher/Performance.cpp
)

add_library(skikobridge SHARED ${SKIKOBRIDGE_SOURCES})
target_compile_options(skikobridge PRIVATE -Wno-nonportable-include-path -Wno-unused-command-line-argument)
target_link_options(skikobridge PRIVATE "LINKER:-u,Compose_cpfCmpVendorInfo")

# Stamp the banner when ninja runs. Configure-time $ENV is not re-read if hvigor
# incremental keeps .cxx. The stamp target is always built before this library.
set(CPF_CMP_VERSION_HEADER "${CMAKE_CURRENT_BINARY_DIR}/CpfCmpVersion.h")
add_custom_target(cpf_cmp_version_header ALL
    COMMAND ${CMAKE_COMMAND} -DOUT=${CPF_CMP_VERSION_HEADER} -P ${CMAKE_CURRENT_SOURCE_DIR}/write_cpf_cmp_version.cmake
    BYPRODUCTS ${CPF_CMP_VERSION_HEADER}
    VERBATIM
    COMMENT "Stamp CPF CMP vendor version"
)
add_dependencies(skikobridge cpf_cmp_version_header)
target_include_directories(skikobridge PRIVATE "${CMAKE_CURRENT_BINARY_DIR}")
set_source_files_properties(
    ${SKIKOBRIDGE_ROOT}/CpfCmpVendorInfo.cpp
    PROPERTIES OBJECT_DEPENDS "${CPF_CMP_VERSION_HEADER}"
)
string(REPLACE "-Wl,--no-undefined" "" CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS}")
string(REPLACE "-Wl,--fatal-warnings" "-Wl,--no-fatal-warnings" CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS}")

target_link_libraries(skikobridge PUBLIC libace_napi.z.so)
target_link_libraries(skikobridge PUBLIC ${libnative_vsync-lib})
target_link_libraries(skikobridge PUBLIC ${libhitrace-lib})
target_link_libraries(skikobridge PUBLIC ${EGL-lib} ${GLES-lib} ${hilog-lib} ${libace-lib} ${libnapi-lib} ${libuv-lib})

cmake_minimum_required(VERSION 3.22)
project(wireopus C)

# libopus 1.5.2 (BSD licence), straight from xiph.org, checked against its hash.
include(FetchContent)
if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW)
endif()
set(OPUS_BUILD_PROGRAMS OFF)
set(OPUS_BUILD_TESTING OFF)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF)
set(OPUS_BUILD_SHARED_LIBRARY OFF)
set(BUILD_SHARED_LIBS OFF)
set(BUILD_TESTING OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
FetchContent_Declare(opus
    URL https://github.com/xiph/opus/releases/download/v1.5.2/opus-1.5.2.tar.gz
        https://downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz
    URL_HASH SHA256=65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1)
FetchContent_MakeAvailable(opus)

add_library(wireopus SHARED opus_jni.c)
target_link_libraries(wireopus PRIVATE opus)
if(ANDROID)
    # Phones with 16 KB memory pages refuse libraries aligned to 4 KB.
    target_link_options(wireopus PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--exclude-libs,ALL)
else()
    # The unit tests load the same code on the computer that builds the app.
    find_package(JNI REQUIRED)
    target_include_directories(wireopus PRIVATE ${JNI_INCLUDE_DIRS})
endif()

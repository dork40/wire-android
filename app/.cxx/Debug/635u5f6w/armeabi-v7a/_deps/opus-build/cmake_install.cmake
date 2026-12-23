# Install script for directory: /home/dorki/projects/wire-android-voice/app/.cxx/Debug/635u5f6w/armeabi-v7a/_deps/opus-src

# Set the install prefix
if(NOT DEFINED CMAKE_INSTALL_PREFIX)
  set(CMAKE_INSTALL_PREFIX "/usr/local")
endif()
string(REGEX REPLACE "/$" "" CMAKE_INSTALL_PREFIX "${CMAKE_INSTALL_PREFIX}")

# Set the install configuration name.
if(NOT DEFINED CMAKE_INSTALL_CONFIG_NAME)
  if(BUILD_TYPE)
    string(REGEX REPLACE "^[^A-Za-z0-9_]+" ""
           CMAKE_INSTALL_CONFIG_NAME "${BUILD_TYPE}")
  else()
    set(CMAKE_INSTALL_CONFIG_NAME "Debug")
  endif()
  message(STATUS "Install configuration: \"${CMAKE_INSTALL_CONFIG_NAME}\"")
endif()

# Set the component getting installed.
if(NOT CMAKE_INSTALL_COMPONENT)
  if(COMPONENT)
    message(STATUS "Install component: \"${COMPONENT}\"")
    set(CMAKE_INSTALL_COMPONENT "${COMPONENT}")
  else()
    set(CMAKE_INSTALL_COMPONENT)
  endif()
endif()

# Install shared libraries without execute permission?
if(NOT DEFINED CMAKE_INSTALL_SO_NO_EXE)
  set(CMAKE_INSTALL_SO_NO_EXE "0")
endif()

# Is this installation the result of a crosscompile?
if(NOT DEFINED CMAKE_CROSSCOMPILING)
  set(CMAKE_CROSSCOMPILING "TRUE")
endif()

# Set default install directory permissions.
if(NOT DEFINED CMAKE_OBJDUMP)
  set(CMAKE_OBJDUMP "/home/dorki/Android/Sdk/ndk/27.0.12077973/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objdump")
endif()

if("x${CMAKE_INSTALL_COMPONENT}x" STREQUAL "xUnspecifiedx" OR NOT CMAKE_INSTALL_COMPONENT)
  file(INSTALL DESTINATION "${CMAKE_INSTALL_PREFIX}/lib" TYPE STATIC_LIBRARY FILES "/home/dorki/projects/wire-android-voice/app/.cxx/Debug/635u5f6w/armeabi-v7a/_deps/opus-build/libopus.a")
endif()

if("x${CMAKE_INSTALL_COMPONENT}x" STREQUAL "xUnspecifiedx" OR NOT CMAKE_INSTALL_COMPONENT)
  file(INSTALL DESTINATION "${CMAKE_INSTALL_PREFIX}/include/opus" TYPE FILE FILES
    "/home/dorki/projects/wire-android-voice/app/.cxx/Debug/635u5f6w/armeabi-v7a/_deps/opus-src/include/opus.h"
    "/home/dorki/projects/wire-android-voice/app/.cxx/Debug/635u5f6w/armeabi-v7a/_deps/opus-src/include/opus_defines.h"
    "/home/dorki/projects/wire-android-voice/app/.cxx/Debug/635u5f6w/armeabi-v7a/_deps/opus-src/include/opus_multistream.h"
    "/home/dorki/projects/wire-android-voice/app/.cxx/Debug/635u5f6w/armeabi-v7a/_deps/opus-src/include/opus_projection.h"
    "/home/dorki/projects/wire-android-voice/app/.cxx/Debug/635u5f6w/armeabi-v7a/_deps/opus-src/include/opus_types.h"
    )
endif()


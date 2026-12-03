#
# Copyright 2024 The Android Open Source Project
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

cmake_minimum_required(VERSION 3.21.0 FATAL_ERROR)

# Enable C++11 features.
set(CMAKE_CXX_STANDARD 11)

# Define project name for your JNI module
project(libflacJNI C CXX)

set(libflac_jni_root "${CMAKE_CURRENT_SOURCE_DIR}")

# Apply the same relative source locations to the bundled libFLAC.
add_compile_options(
    "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=."
    "-ffile-prefix-map=${CMAKE_CURRENT_BINARY_DIR}=."
    "-ffile-prefix-map=${ANDROID_NDK}=ndk"
)

# Build libflac.
add_subdirectory("${libflac_jni_root}/libflac"
                 EXCLUDE_FROM_ALL)

# Build libflacJNI.
add_library(flacJNI
            SHARED
            flac_jni.cc
            flac_parser.cc)

# Add the include directory from libflac.
include_directories("${libflac_jni_root}/libflac/include")

# Locate NDK log library.
find_library(android_log_lib log)

# Link libflacJNI against used libraries.
target_link_libraries(flacJNI
                      PRIVATE android
                      PRIVATE FLAC
                      PRIVATE ${android_log_lib})

# 16 KB page-size devices (B14-5, audit A-07). NDK r28+ already aligns the LOAD segments to 16 KB
# (max-page-size), but the end of the RELRO segment is still rounded to the system's 4 KB common page size, so it
# ends mid-page on a 16 KB device. Both flags, explicitly, so the result does not depend on the NDK's default.
# Checked on the built APK and AAB with PixelPlayerOSS/tools/page16k/check_page_size.py.
target_link_options(flacJNI PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)

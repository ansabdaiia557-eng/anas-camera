cmake_minimum_required(VERSION 3.22.1)
project(sr)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# the ncnn release archive is unpacked here by the build workflow
set(ncnn_DIR ${CMAKE_SOURCE_DIR}/ncnn/lib/cmake/ncnn)
find_package(ncnn REQUIRED)

add_library(sr SHARED sr.cpp)
target_link_libraries(sr ncnn jnigraphics android log vulkan)

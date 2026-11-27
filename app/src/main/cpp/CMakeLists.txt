cmake_minimum_required(VERSION 3.22)
project(boltdl C)
# CPython's Android build (third_party/fetch.sh). The same libpython is packed into the APK (tools/pack.py).
set(PY ${CMAKE_SOURCE_DIR}/../../../../third_party/src/python/prefix)
add_library(boltdl SHARED py.c)
target_compile_options(boltdl PRIVATE -O2 -Wall)
target_include_directories(boltdl PRIVATE ${PY}/include/python3.14)
target_link_libraries(boltdl ${PY}/lib/libpython3.14.so log)

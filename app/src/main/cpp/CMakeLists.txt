cmake_minimum_required(VERSION 3.22.1)
project(msnative C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(DEPS ${CMAKE_CURRENT_SOURCE_DIR}/deps/${ANDROID_ABI})

add_library(msnative SHARED msnative.cpp)
target_include_directories(msnative PRIVATE ${DEPS}/include ${DEPS}/include/taglib)
target_compile_definitions(msnative PRIVATE FLAC__NO_DLL TAGLIB_STATIC CHROMAPRINT_NODLL __STDC_CONSTANT_MACROS)

# ordine: prima chi usa, poi chi è usato
foreach(lib avformat avcodec swresample avutil mp3lame FLAC tag chromaprint)
  add_library(dep_${lib} STATIC IMPORTED)
  set_target_properties(dep_${lib} PROPERTIES IMPORTED_LOCATION ${DEPS}/lib/lib${lib}.a)
endforeach()

target_link_libraries(msnative dep_avformat dep_avcodec dep_swresample dep_avutil dep_mp3lame dep_FLAC dep_tag dep_chromaprint log m)
# pagine da 16 KB (Android 15+)
target_link_options(msnative PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--exclude-libs,ALL")
# anche nella build di debug il codice nativo è ottimizzato; si scartano funzioni e dati non usati
target_compile_options(msnative PRIVATE -O2 -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(msnative PRIVATE "-Wl,--gc-sections" "-Wl,--icf=safe" "-Wl,-O2")

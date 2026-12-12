cmake_minimum_required(VERSION 3.10)
project(mp3lame C)
set(S ${LAME_SRC}/libmp3lame)
add_library(mp3lame STATIC
  ${S}/bitstream.c ${S}/encoder.c ${S}/fft.c ${S}/gain_analysis.c ${S}/id3tag.c ${S}/lame.c
  ${S}/mpglib_interface.c ${S}/newmdct.c ${S}/presets.c ${S}/psymodel.c ${S}/quantize.c
  ${S}/quantize_pvt.c ${S}/reservoir.c ${S}/set_get.c ${S}/tables.c ${S}/takehiro.c ${S}/util.c
  ${S}/vbrquantize.c ${S}/VbrTag.c ${S}/version.c)
target_include_directories(mp3lame PRIVATE ${CMAKE_CURRENT_SOURCE_DIR} ${LAME_SRC}/include ${S})
target_compile_definitions(mp3lame PRIVATE HAVE_CONFIG_H)
target_compile_options(mp3lame PRIVATE -O2 -w)
install(TARGETS mp3lame ARCHIVE DESTINATION lib)
install(FILES ${LAME_SRC}/include/lame.h DESTINATION include/lame)

cmake_minimum_required(VERSION 3.22.1)
project(pocketspectra C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(TP ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party)

get_filename_component(REPO_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/../../../.. ABSOLUTE)

if(NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    # fast-math, but NaN and infinity stay real values: the code uses NAN as "no value"
    add_compile_options(-O3 -ffast-math -fno-finite-math-only)
    # __FILE__ and friends relative to the repository: no build machine path in the release libraries
    add_compile_options(-ffile-prefix-map=${REPO_ROOT}=.)
endif()

# ---------------------------------------------------------------- libusb
add_library(usb1 STATIC
    ${TP}/libusb/libusb/core.c
    ${TP}/libusb/libusb/descriptor.c
    ${TP}/libusb/libusb/hotplug.c
    ${TP}/libusb/libusb/io.c
    ${TP}/libusb/libusb/sync.c
    ${TP}/libusb/libusb/strerror.c
    ${TP}/libusb/libusb/os/linux_usbfs.c
    ${TP}/libusb/libusb/os/linux_netlink.c
    ${TP}/libusb/libusb/os/events_posix.c
    ${TP}/libusb/libusb/os/threads_posix.c)
target_include_directories(usb1 PUBLIC ${TP}/libusb/libusb PRIVATE ${TP}/libusb/android ${CMAKE_CURRENT_SOURCE_DIR}/gen)
target_compile_options(usb1 PRIVATE -w)
target_link_libraries(usb1 log)

# ---------------------------------------------------------------- librtlsdr
add_library(rtlsdr STATIC
    ${TP}/rtl-sdr/src/librtlsdr.c
    ${TP}/rtl-sdr/src/tuner_e4k.c
    ${TP}/rtl-sdr/src/tuner_fc0012.c
    ${TP}/rtl-sdr/src/tuner_fc0013.c
    ${TP}/rtl-sdr/src/tuner_fc2580.c
    ${TP}/rtl-sdr/src/tuner_r82xx.c)
target_include_directories(rtlsdr PUBLIC ${TP}/rtl-sdr/include)
target_compile_definitions(rtlsdr PRIVATE DETACH_KERNEL_DRIVER=1 rtlsdr_STATIC)
target_compile_options(rtlsdr PRIVATE -w)
target_link_libraries(rtlsdr usb1)

# ---------------------------------------------------------------- welle.io DAB backend
set(W ${TP}/welle.io/src)
file(GLOB MPG123_SRC
    ${W}/libs/mpg123/compat.c ${W}/libs/mpg123/compat_str.c ${W}/libs/mpg123/parse.c
    ${W}/libs/mpg123/frame.c ${W}/libs/mpg123/format.c ${W}/libs/mpg123/dct64.c
    ${W}/libs/mpg123/equalizer.c ${W}/libs/mpg123/id3.c ${W}/libs/mpg123/icy.c
    ${W}/libs/mpg123/icy2utf8.c ${W}/libs/mpg123/optimize.c ${W}/libs/mpg123/readers.c
    ${W}/libs/mpg123/tabinit.c ${W}/libs/mpg123/libmpg123.c ${W}/libs/mpg123/index.c
    ${W}/libs/mpg123/layer1.c ${W}/libs/mpg123/layer2.c ${W}/libs/mpg123/layer3.c
    ${W}/libs/mpg123/dither.c ${W}/libs/mpg123/feature.c ${W}/libs/mpg123/synth.c
    ${W}/libs/mpg123/synth_real.c ${W}/libs/mpg123/ntom.c ${W}/libs/mpg123/synth_8bit.c
    ${W}/libs/mpg123/synth_s32.c ${W}/libs/mpg123/stringbuf.c)
file(GLOB FAAD_SRC ${W}/libs/faad2/libfaad/*.c)
add_library(welle STATIC
    ${W}/backend/dab-audio.cpp ${W}/backend/decoder_adapter.cpp ${W}/backend/dab_decoder.cpp
    ${W}/backend/dabplus_decoder.cpp ${W}/backend/charsets.cpp ${W}/backend/dab-constants.cpp
    ${W}/backend/mot_manager.cpp ${W}/backend/pad_decoder.cpp ${W}/backend/eep-protection.cpp
    ${W}/backend/fib-processor.cpp ${W}/backend/fic-handler.cpp ${W}/backend/msc-handler.cpp
    ${W}/backend/freq-interleaver.cpp ${W}/backend/ofdm-decoder.cpp ${W}/backend/ofdm-processor.cpp
    ${W}/backend/phasereference.cpp ${W}/backend/phasetable.cpp ${W}/backend/tii-decoder.cpp
    ${W}/backend/protTables.cpp ${W}/backend/radio-receiver.cpp ${W}/backend/tools.cpp
    ${W}/backend/uep-protection.cpp ${W}/backend/viterbi.cpp
    ${W}/various/Xtan2.cpp ${W}/various/channels.cpp ${W}/various/fft.cpp
    ${W}/various/profiling.cpp ${W}/various/wavfile.c
    ${W}/libs/fec/decode_rs_char.c ${W}/libs/fec/encode_rs_char.c ${W}/libs/fec/init_rs_char.c
    ${W}/libs/kiss_fft/kiss_fft.c
    ${MPG123_SRC} ${FAAD_SRC})
target_include_directories(welle PUBLIC
    ${W} ${W}/backend ${W}/various ${W}/input ${W}/libs/fec ${W}/libs/kiss_fft
    PRIVATE ${W}/libs/mpg123 ${W}/libs/faad2 ${W}/libs/faad2/include ${W}/libs/faad2/libfaad
    ${W}/libs/faad2/libfaad/codebook)
target_compile_definitions(welle PUBLIC KISSFFT DABLIN_AAC_FAAD2 PRIVATE OPT_GENERIC HAVE_CONFIG_H)
target_compile_options(welle PRIVATE -w)

# ---------------------------------------------------------------- our engine
# ---------------------------------------------------------------- mbelib (AMBE+2 speech for DMR/dPMR, ISC)
add_library(mbe STATIC
    ${TP}/mbelib/ecc.c ${TP}/mbelib/mbelib.c ${TP}/mbelib/ambe3600x2400.c ${TP}/mbelib/ambe3600x2450.c
    ${TP}/mbelib/imbe7200x4400.c ${TP}/mbelib/imbe7100x4400.c)
target_include_directories(mbe PUBLIC ${TP}/mbelib)
target_compile_options(mbe PRIVATE -w)

add_library(pocketspectra SHARED
    engine.cpp
    sdr_device.cpp
    recorder.cpp
    dsp.cpp
    analog_rx.cpp
    noise_reduction.cpp
    rs41.cpp
    sonde_fsk.cpp
    dfm.cpp
    m10.cpp
    m20.cpp
    vdl2.cpp
    dmr.cpp
    dpmr.cpp
    dmr_voice.cpp
    rds.cpp
    ais_rx.cpp
    acars_rx.cpp
    dab_rx.cpp
    fifo_writer.cpp
    audio_out.cpp
    spectrum.cpp
    jni.cpp)
target_link_libraries(pocketspectra rtlsdr welle mbe aaudio log android)
target_compile_definitions(pocketspectra PRIVATE PS_WITH_MBE)
target_compile_options(pocketspectra PRIVATE -Wall -Wextra)

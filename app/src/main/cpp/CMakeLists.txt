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
    # the NDK's own headers too: their absolute paths end up in the debug information, from which
    # the linker computes the build ID that stays in the stripped library, so it would depend on
    # where the SDK is installed
    # only where there is an NDK: in the Linux build the variable is empty, and a map with an empty
    # old prefix matches every path, so the repository map above would never apply
    if(ANDROID_NDK)
        add_compile_options(-ffile-prefix-map=${ANDROID_NDK}=/ndk)
    endif()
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

# ---------------------------------------------------------------- libhackrf (HackRF One, rad1o; receive only, hackrf_sdr.h)
add_library(hackrf STATIC ${TP}/hackrf/libhackrf/src/hackrf.c)
target_include_directories(hackrf PUBLIC ${TP}/hackrf/libhackrf/src)
target_compile_definitions(hackrf PRIVATE LIBRARY_RELEASE="v2026.01.3")
target_compile_options(hackrf PRIVATE -w)
target_link_libraries(hackrf usb1)

# ---------------------------------------------------------------- welle.io DAB backend
set(W ${TP}/welle.io/src)
file(GLOB MPG123_SRC
    ${W}/libs/mpg123/compat/compat.c ${W}/libs/mpg123/compat/compat_str.c
    ${W}/libs/mpg123/libmpg123/parse.c ${W}/libs/mpg123/libmpg123/frame.c
    ${W}/libs/mpg123/libmpg123/format.c ${W}/libs/mpg123/libmpg123/dct64.c
    ${W}/libs/mpg123/libmpg123/equalizer.c ${W}/libs/mpg123/libmpg123/id3.c
    ${W}/libs/mpg123/libmpg123/icy.c ${W}/libs/mpg123/libmpg123/icy2utf8.c
    ${W}/libs/mpg123/libmpg123/optimize.c ${W}/libs/mpg123/libmpg123/readers.c
    ${W}/libs/mpg123/libmpg123/tabinit.c ${W}/libs/mpg123/libmpg123/libmpg123.c
    ${W}/libs/mpg123/libmpg123/lfs_wrap.c ${W}/libs/mpg123/libmpg123/index.c
    ${W}/libs/mpg123/libmpg123/layer1.c ${W}/libs/mpg123/libmpg123/layer2.c
    ${W}/libs/mpg123/libmpg123/layer3.c ${W}/libs/mpg123/libmpg123/dither.c
    ${W}/libs/mpg123/libmpg123/feature.c ${W}/libs/mpg123/libmpg123/synth.c
    ${W}/libs/mpg123/libmpg123/synth_real.c ${W}/libs/mpg123/libmpg123/ntom.c
    ${W}/libs/mpg123/libmpg123/synth_8bit.c ${W}/libs/mpg123/libmpg123/synth_s32.c
    ${W}/libs/mpg123/libmpg123/stringbuf.c)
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
    PRIVATE ${W}/libs/mpg123 ${W}/libs/mpg123/include ${W}/libs/faad2 ${W}/libs/faad2/include ${W}/libs/faad2/libfaad
    ${W}/libs/faad2/libfaad/codebook)
target_compile_definitions(welle PUBLIC KISSFFT DABLIN_AAC_FAAD2 PRIVATE OPT_GENERIC HAVE_CONFIG_H)
target_compile_options(welle PRIVATE -w)

# ---------------------------------------------------------------- our engine
# ---------------------------------------------------------------- mbelib (speech for DMR/dPMR/NXDN, D-STAR, System Fusion, ISC)
add_library(mbe STATIC
    ${TP}/mbelib/ecc.c ${TP}/mbelib/mbelib.c ${TP}/mbelib/ambe3600x2400.c ${TP}/mbelib/ambe3600x2450.c
    ${TP}/mbelib/imbe7200x4400.c ${TP}/mbelib/imbe7100x4400.c)
target_include_directories(mbe PUBLIC ${TP}/mbelib)
target_compile_options(mbe PRIVATE -w)

# ---------------------------------------------------------------- ft8_lib (FT8/FT4 decoder, MIT)
# It brings its own KISS FFT (with the real-input transform welle.io's copy lacks); the five
# names both copies define get a prefix here, so each library keeps its own.
add_library(ft8 STATIC
    ${TP}/ft8_lib/ft8/constants.c ${TP}/ft8_lib/ft8/crc.c ${TP}/ft8_lib/ft8/decode.c ${TP}/ft8_lib/ft8/encode.c
    ${TP}/ft8_lib/ft8/ldpc.c ${TP}/ft8_lib/ft8/message.c ${TP}/ft8_lib/ft8/text.c
    ${TP}/ft8_lib/common/monitor.c ${TP}/ft8_lib/fft/kiss_fft.c ${TP}/ft8_lib/fft/kiss_fftr.c)
target_include_directories(ft8 PUBLIC ${TP}/ft8_lib)
target_compile_definitions(ft8 PRIVATE "LOG_PRINTF(...)=((void)0)"
    kiss_fft=ft8_kiss_fft kiss_fft_alloc=ft8_kiss_fft_alloc kiss_fft_stride=ft8_kiss_fft_stride
    kiss_fft_cleanup=ft8_kiss_fft_cleanup kiss_fft_next_fast_size=ft8_kiss_fft_next_fast_size)
target_compile_options(ft8 PRIVATE -w)

# ---------------------------------------------------------------- code of Q65 (from WSJT-X, GPL-3)
# q65.c includes fadengauss.c and fadenlorentz.c.
add_library(q65code STATIC
    ${TP}/q65/q65.c ${TP}/q65/qracodes.c ${TP}/q65/pdmath.c ${TP}/q65/npfwht.c ${TP}/q65/qra15_65_64_irr_e23.c)
target_include_directories(q65code PUBLIC ${TP})
target_compile_options(q65code PRIVATE -w)

# ---------------------------------------------------------------- libmpeg2 (MPEG-1/2 video, GPL-2.0-or-later)
set(MP2V ${TP}/libmpeg2)
add_library(mpeg2 STATIC
    ${MP2V}/libmpeg2/alloc.c ${MP2V}/libmpeg2/cpu_accel.c ${MP2V}/libmpeg2/cpu_state.c ${MP2V}/libmpeg2/decode.c
    ${MP2V}/libmpeg2/header.c ${MP2V}/libmpeg2/idct.c ${MP2V}/libmpeg2/motion_comp.c ${MP2V}/libmpeg2/slice.c)
target_include_directories(mpeg2 PUBLIC ${MP2V}/include PRIVATE ${MP2V}/pocketspectra ${MP2V}/libmpeg2)
target_compile_options(mpeg2 PRIVATE -w)

# ---------------------------------------------------------------- codec2 (Codec 2 speech for M17, FreeDV, LGPL-2.1)
# The codec core and the FreeDV modems. M17 uses the codec's modes 3200 and 1600, FreeDV 1300 and
# 700C; the code of the others stays in codec2.c, so their tables are needed to link. The same goes
# for FreeDV: freedv_api.c names every modem and ldpc_codes.c every code; what is never called or
# read is dropped by the linker (--gc-sections) as far as it can tell. The codebook tables codec2's own build generates
# are checked in under generated/ (scripts/codec2_generated.sh). Its KISS FFT gets a prefix:
# welle.io has a copy of its own.
set(C2 ${TP}/codec2)
add_library(codec2 STATIC
    ${C2}/src/codec2.c ${C2}/src/codec2_fft.c ${C2}/src/interp.c ${C2}/src/lpc.c ${C2}/src/lsp.c
    ${C2}/src/mbest.c ${C2}/src/newamp1.c ${C2}/src/nlp.c ${C2}/src/pack.c ${C2}/src/phase.c
    ${C2}/src/postfilter.c ${C2}/src/quantise.c ${C2}/src/sine.c ${C2}/src/kiss_fft.c ${C2}/src/kiss_fftr.c
    ${C2}/generated/codebook.c ${C2}/generated/codebookd.c ${C2}/generated/codebookjmv.c
    ${C2}/generated/codebookge.c ${C2}/generated/codebooknewamp1.c ${C2}/generated/codebooknewamp1_energy.c
    # FreeDV
    ${C2}/src/codec2_fifo.c ${C2}/src/cohpsk.c ${C2}/src/dump.c ${C2}/src/fdmdv.c ${C2}/src/filter.c
    ${C2}/src/fm.c ${C2}/src/fmfsk.c ${C2}/src/freedv_1600.c ${C2}/src/freedv_2020.c ${C2}/src/freedv_700.c
    ${C2}/src/freedv_api.c ${C2}/src/freedv_data_channel.c ${C2}/src/freedv_fsk.c ${C2}/src/freedv_vhf_framing.c
    ${C2}/src/fsk.c ${C2}/src/golay23.c ${C2}/src/gp_interleaver.c ${C2}/src/interldpc.c ${C2}/src/ldpc_codes.c
    ${C2}/src/linreg.c ${C2}/src/modem_stats.c ${C2}/src/mpdecode_core.c ${C2}/src/ofdm.c ${C2}/src/ofdm_mode.c
    ${C2}/src/phi0.c ${C2}/src/varicode.c ${C2}/src/HRA_112_112.c ${C2}/src/HRA_56_56.c
    ${C2}/src/HRAa_1536_512.c ${C2}/src/HRAb_396_504.c ${C2}/src/H_1024_2048_4f.c ${C2}/src/H_128_256_5.c
    ${C2}/src/H_16200_9720.c ${C2}/src/H_2064_516_sparse.c ${C2}/src/H_212_158.c ${C2}/src/H_256_512_4.c
    ${C2}/src/H_256_768_22.c ${C2}/src/H_4096_8192_3d.c)
target_include_directories(codec2 PUBLIC ${C2}/src ${C2}/generated)
target_compile_definitions(codec2 PUBLIC CODEC2_MODE_EN_DEFAULT=0 CODEC2_MODE_3200_EN=1 CODEC2_MODE_1600_EN=1
    CODEC2_MODE_1300_EN=1 CODEC2_MODE_700C_EN=1 FREEDV_MODE_EN_DEFAULT=0 FREEDV_MODE_1600_EN=1 FREEDV_MODE_700C_EN=1
    FREEDV_MODE_700D_EN=1 FREEDV_MODE_700E_EN=1
    PRIVATE GIT_HASH="1.2.0" kiss_fft=c2_kiss_fft kiss_fft_alloc=c2_kiss_fft_alloc kiss_fft_stride=c2_kiss_fft_stride
    kiss_fft_cleanup=c2_kiss_fft_cleanup kiss_fft_next_fast_size=c2_kiss_fft_next_fast_size
    kiss_fftr=c2_kiss_fftr kiss_fftr_alloc=c2_kiss_fftr_alloc kiss_fftri=c2_kiss_fftri)
target_compile_options(codec2 PRIVATE -w -ffunction-sections -fdata-sections)
target_link_libraries(codec2 m)

# ---------------------------------------------------------------- RADE receiver (FreeDV, BSD)
# RADE's receivers and, from Opus, the FARGAN vocoder and the neural network code
# (scripts/rade_sources.py). config.h stands for the one of Opus's build.
set(RADE ${TP}/rade)
file(GLOB RADE_SRC ${RADE}/src/*.c ${RADE}/opus/dnn/*.c)
add_library(rade STATIC ${RADE_SRC})
target_include_directories(rade PUBLIC ${RADE} ${RADE}/opus/include ${RADE}/opus/dnn ${RADE}/opus/celt ${RADE}/opus/silk ${RADE}/opus ${RADE}/src)
target_compile_definitions(rade PRIVATE HAVE_CONFIG_H)
target_compile_options(rade PRIVATE -w -O3 -ffunction-sections -fdata-sections)
target_link_libraries(rade m)

# ---------------------------------------------------------------- OpenACELP (TETRA speech, GPL-3.0-or-later)
# The decoder only; the encoder (oa_enc.c) is used by the host tests.
add_library(openacelp STATIC
    ${TP}/openacelp/src/oa_bits.c ${TP}/openacelp/src/oa_dec.c ${TP}/openacelp/src/oa_dsp.c
    ${TP}/openacelp/src/oa_tables_tetra.c)
target_include_directories(openacelp PUBLIC ${TP}/openacelp/include)
target_compile_options(openacelp PRIVATE -w)

add_library(pocketspectra SHARED
    engine.cpp
    sdr_device.cpp
    hackrf_sdr.cpp
    recorder.cpp
    dsp.cpp
    analog_rx.cpp
    cw.cpp
    noise_reduction.cpp
    rs41.cpp
    pager_multi.cpp
    sonde_fsk.cpp
    dfm.cpp
    m10.cpp
    m20.cpp
    packet.cpp bpsk.cpp
    packet_fec.cpp
    vdl2.cpp
    tetra.cpp
    tetrapol.cpp
    p25.cpp
    tetra_dmo.cpp
    tetra_speech.cpp
    tetra_voice.cpp
    voice_auto.cpp
    mpt1327.cpp
    hdlc4800.cpp
    dmr.cpp
    dpmr.cpp
    nxdn.cpp
    dstar.cpp
    p25_voice.cpp
    p25p2_voice.cpp
    ysf.cpp
    dmr_voice.cpp
    ft8_rx.cpp
    wspr.cpp
    js8.cpp
    q65.cpp
    msk144.cpp
    fst4.cpp
    m17.cpp
    m17_voice.cpp
    freedv_rx.cpp
    rds.cpp
    ais_rx.cpp
    acars_rx.cpp
    wmbus.cpp
    lora.cpp
    iridium.cpp
    dect.cpp
    cvbs.cpp
    atv_rx.cpp
    dvb_fec.cpp
    dvbs_demod.cpp
    dvbs_rx.cpp
    dvbt_rx.cpp
    dvbt2_frame.cpp
    dvbt2_sync.cpp
    dvbt2_demod.cpp
    dvbt2_rx.cpp
    ts_demux.cpp
    ts_decode.cpp
    ts_player.cpp
    dab_rx.cpp
    fifo_writer.cpp
    audio_out.cpp
    spectrum.cpp
    search_spectrum.cpp
    spur_filter.cpp
    spur_cal.cpp
    jni.cpp)
target_link_libraries(pocketspectra rtlsdr hackrf welle mbe ft8 q65code codec2 mpeg2 rade openacelp aaudio log android)
target_compile_definitions(pocketspectra PRIVATE PS_WITH_MBE)
# LDPC tables; and the headers of the decoders inside welle (ts_decode.cpp uses them directly)
target_include_directories(pocketspectra PRIVATE ${TP}/xdsopl-ldpc ${W}/libs/mpg123/include ${W}/libs/faad2/include)
target_compile_options(pocketspectra PRIVATE -Wall -Wextra)
# Only the JNI entry points (JNIEXPORT) are exported: the engine's own code is hidden, the symbols
# of the static libraries above are not re-exported, and code nothing calls is dropped by the linker
set_target_properties(pocketspectra PROPERTIES
    C_VISIBILITY_PRESET hidden CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)
target_link_options(pocketspectra PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections)

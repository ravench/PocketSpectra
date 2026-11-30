#!/bin/bash
# Host tests for all signal paths of Pocket Spectra, using the app's own native code
# (copied next to stub headers for AAudio/Android log) and host builds of the decoders.
#   dsp    synthetic FM stereo / NFM / AM / SSB / squelch through AnalogRx
#   dab    real DAB+ recording (Melbourne 9A) through DabRx + welle.io
#   ism    real sensor recordings through FifoWriter -> rtl_433
#   adsb   real Mode-S recording, live-paced through a FIFO -> dump1090
#   nr     noise reduction: tone in noise, clean tone, bypass
#   wfm    UKW: automatic filter width against neighbours, stereo blend, carrier offset for the calibration
#   snr    global SNR display: true in-channel SNR of FM/AM stations vs. the shown value
#   tone   tone squelch: CTCSS (all 50 tones) and DCS (104 codes, both polarities) in speech and noise, NFM path
#   scan   scanner automatic squelch: noise / carrier / speech detection (NFM quieting, AM coherence)
#   perf   computing load of every path and a 10-minute UKW long run (memory, audio continuity)
#   afc    automatic fine tuning: AM, AM-Sync, NFM, CW off-frequency, noise, neighbour channel
#   sonde  own RS41 radiosonde transmitter (GFSK, scrambled frames, GPS) -> AnalogRx NFM -> Rs41Decoder
#   sonde_dfm  own Graw DFM transmitter (DFM-09/17/06: Hamming, interleaving, Manchester, serial over several
#          frames) -> channel filter + discriminator -> DfmDecoder; lost and damaged frames, noise, filter width
#   sonde_m10  own Meteomodem M10 transmitter (Trimble/Gtop frames, checksum and coding against the reference
#          tables) -> M10Decoder; noise over sample rate and filter width
#   sonde_m20  own Meteomodem M20 transmitter -> M20Decoder; M10 and M20 do not take each other's frames
#   vdl2   own VDL2 transmitter (AVLC/ACARS, HDLC, RS interleave, header FEC, scrambler, D8PSK) -> Vdl2Decoder
#   dmr    own DMR repeater transmitter (two slots, LC header/terminator, voice superframes with EMB and
#          embedded LC) -> DmrDecoder, also at 240 kS/s; late entry, encrypted calls, 20 s calls with clock
#          offset and noise; speech output (voice_out.h): gaps, clicks, images against the former output
#   dpmr   own dPMR transmitter (FS2 frames, CCH with IDs, AMBE frames) -> DpmrDecoder
#   aprs   AFSK1200 test transmitter -> multimon-ng -A (APRS mode) at two noise levels
#   engine USB ring buffer, stall watchdog, hung-stick close and reconnect (fake driver), rtl_tcp source (fake server), raw recording + playback, WAV
#   apt    own NOAA APT encoder: WAV import and wide FM through AnalogRx -> AptDecoder
#   lrpt   own LRPT link-layer transmitter (RS, scrambler, K=7 code, QPSK 72k, Doppler) as
#          u8 I/Q at 250 kS/s -> meteor_demod -> meteor_decode: sync, Viterbi and RS must succeed
#   rds    own RDS encoder (0A/2A/4A) in an FM stereo multiplex -> AnalogRx -> RdsDecoder
#   ais    own AIS transmitter (real AIVDM payloads, HDLC, NRZI, GMSK) on both channels -> AisRx
#   acars  own ACARS transmitter (ARINC 618 frames, MSK on AM, both tone conventions) -> AcarsRx
#   pager  synthetic POCSAG 512/1200/2400 -> AnalogRx NFM + PCM tap -> multimon-ng
# Usage: tests/run_all.sh [dsp dab ism adsb pager]
set -e -o pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$ROOT/tests; APP=$ROOT/app/src/main/cpp; H=$ROOT/build/host
TESTS=${*:-dsp wfm snr tone scan perf nr afc sonde sonde_dfm sonde_m10 sonde_m20 vdl2 dmr dpmr rds ais acars engine dab ism adsb pager aprs sstv apt lrpt}
mkdir -p $H

stage() { # dir files... -> copies app sources + stubs into build/host/<dir>
  local d=$H/$1; shift
  mkdir -p $d/android; cp $T/android/log.h $d/android/
  for f in "$@"; do cp $APP/$f $d/; done
  echo $d
}

report() { # label command... -> prints the label and the command's output, fails when the command does
  local l=$1 out rc=0; shift
  out=$("$@") || rc=$?
  echo "   $l$out"; return $rc
}

host_tools() {
  [ -x $H/rtl_433/src/rtl_433 ] || { cmake -S $ROOT/third_party/rtl_433 -B $H/rtl_433 -DENABLE_RTLSDR=OFF -DENABLE_SOAPYSDR=OFF -DENABLE_OPENSSL=OFF -DBUILD_TESTING=OFF >/dev/null && cmake --build $H/rtl_433 --target rtl_433 -j >/dev/null; }
  [ -x $H/multimon/multimon-ng ] || { cmake -S $ROOT/third_party/multimon-ng -B $H/multimon -DX11_SUPPORT=OFF -DPULSE_AUDIO_SUPPORT=OFF >/dev/null && cmake --build $H/multimon -j >/dev/null; }
  [ -x $H/dump1090/dump1090 ] || { rm -rf $H/dump1090 && cp -r $ROOT/third_party/dump1090 $H/dump1090 && make -C $H/dump1090 -j dump1090 RTLSDR=no BLADERF=no HACKRF=no LIMESDR=no SOAPYSDR=no CPPFLAGS="-I$ROOT/scripts/android_stubs" DUMP1090_CFLAGS="-std=c11 -fno-common -w" LIBS_CURSES= >/dev/null; }
}

# real-world recordings without a licence statement are downloaded, not stored in git
case " $TESTS " in *" dab "*|*" ism "*) bash $ROOT/scripts/fetch_testdata.sh ;; esac

for t in $TESTS; do
  echo "================ $t"
  case $t in
    dsp)
      D=$(stage dsp dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dsp/test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ;;
    snr)
      D=$(stage snr dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/snr/snr_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/snr_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ${SNR_ARGS:-} ;;
    tone)
      D=$(stage tone dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/tone/tone_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/tone_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ;;
    nr)
      D=$(stage nr noise_reduction.h noise_reduction.cpp)
      cp $T/nr/nr_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/nr_test.cpp $D/noise_reduction.cpp
      $D/t ;;
    wfm)
      D=$(stage wfm dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/wfm/wfm_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/wfm_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ${WFM_ARGS:-} ;;
    scan)
      D=$(stage scan dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/scan/scan_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/scan_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ${SCAN_ARGS:-} ;;
    perf)
      D=$(stage perf dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp ais_rx.h ais_rx.cpp acars_rx.h acars_rx.cpp spectrum.h spectrum.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/perf/audio_out.h $T/perf/perf_test.cpp $D/
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      g++ -O3 -ffast-math -fno-finite-math-only -std=c++17 -I$D -I$KF -o $D/t $D/perf_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/ais_rx.cpp $D/acars_rx.cpp $D/spectrum.cpp $D/fifo_writer.cpp $KF/kiss_fft.c -pthread
      $D/t ${PERF_SECS:-600} ;;
    afc)
      D=$(stage afc dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/afc/afc_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/afc_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ;;
    sonde)
      D=$(stage sonde dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sonde/rs41_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/rs41_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ;;
    sonde_dfm|sonde_m10|sonde_m20)
      n=${t#sonde_}
      D=$(stage $t dsp.h dsp.cpp common.h sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp)
      cp $T/sonde/sonde_tx.h $T/sonde/${n}_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/${n}_test.cpp $D/dsp.cpp $D/sonde_fsk.cpp $D/dfm.cpp $D/m10.cpp $D/m20.cpp
      $D/t ;;
    vdl2)
      D=$(stage vdl2 dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/vdl2/vdl2_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/vdl2_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ;;
    dmr)
      D=$(stage dmr dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dmr/dmr_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/dmr_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ;;
    dpmr)
      D=$(stage dpmr dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dpmr/dpmr_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/dpmr_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t ;;
    rds)
      D=$(stage rds dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/rds/rds_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/rds_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      for c in "0.01 8 0" "0.3 8 3000" "0.6 10 -2000"; do set -- $c; echo -n "   Rauschen $1, Ablage $3 Hz: "; $D/t $1 $2 $3 | tr '\n' ' '; echo; done
      # realistic: RDS at 2 kHz deviation, loud compressed music, 5 us multipath echo at -8 dB
      for c in "0.01 8 0 0.027 1" "0.2 8 0 0.027 1"; do set -- $c; echo -n "   Musik + Mehrweg, RDS 2 kHz, Rauschen $1: "; $D/t $@ | tr '\n' ' '; echo; done
      # sample gap at 3 s (retune of the stick, USB hiccup): back within a second
      for g in 777 5000; do echo -n "   Lücke $g Samples: "; $D/t 0.01 5 0 0.045 0 $g | tr '\n' ' '; echo; done ;;
    ais)
      D=$(stage ais dsp.h dsp.cpp ais_rx.h ais_rx.cpp common.h)
      cp $T/ais/ais_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/ais_test.cpp $D/dsp.cpp $D/ais_rx.cpp -pthread
      for c in "0.01 0" "0.05 3000" "0.15 -4000" "0.25 2000"; do set -- $c; echo -n "   Rauschen $1, Frequenzfehler $2 Hz: "; $D/t $1 $2; done
      echo -n "   "; $D/t noise 300 ;;
    acars)
      D=$(stage acars dsp.h dsp.cpp acars_rx.h acars_rx.cpp common.h)
      cp $T/acars/acars_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/acars_test.cpp $D/dsp.cpp $D/acars_rx.cpp -pthread
      for c in "0.01 0 0" "0.01 1 0" "0.15 1 -200" "0.5 0 200"; do set -- $c; echo -n "   Rauschen $1, Konvention $2, Bitrate $3 ppm: "; $D/t $1 $2 $3; done ;;
    engine)
      D=$(stage engine engine.h engine.cpp sdr_device.h sdr_device.cpp recorder.h recorder.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp ais_rx.h ais_rx.cpp acars_rx.h acars_rx.cpp dsp.h dsp.cpp spectrum.h spectrum.cpp fifo_writer.h fifo_writer.cpp common.h)
      cp $T/engine/*.h $T/engine/*.cpp $D/
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      g++ -O2 -std=c++17 -I$D -I$KF -o $D/t $D/main.cpp $D/engine.cpp $D/sdr_device.cpp $D/recorder.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/ais_rx.cpp $D/acars_rx.cpp $D/dsp.cpp $D/spectrum.cpp $D/fifo_writer.cpp $D/fake_rtlsdr.cpp $KF/kiss_fft.c -pthread
      $D/t $D/fifo 2>&1 | grep -v "^PocketSpectra" ;;
    dab)
      D=$(stage dab dab_rx.h dab_rx.cpp common.h)
      cp $T/dab/audio_out.h $T/dab/main.cpp $D/
      cmake -S $T/dab -B $D/b -G Ninja -DSTAGE=$D >/dev/null && cmake --build $D/b >/dev/null
      $D/b/dabtest $T/data/dab_melbourne_9A_2048k.cu8 2>/dev/null | grep -E "^t=|^audio|^slides" ;
      $D/b/dabtest $T/data/dab_melbourne_9A_2048k.cu8 2>/dev/null | grep STATE | python3 -I -c "
import sys,json; s=json.loads(sys.stdin.read()[6:]); print('ensemble:',s['ensemble'],'| services:',len(s['services']),'| sync:',s['sync'],'| snr: %.1f'%s['snr'],'| mode:',s['mode'],'| Frequenzkorrektur:',s['corr'],'Hz')
ok=s['ensemble'].strip()=='DAB Melbourne 1' and len(s['services'])>=20 and s['sync']==1 and 'HE-AAC' in s['mode']
print('   OK   Ensemble, 20+ Sender, Sync, HE-AAC-Ton' if ok else '   FAIL DAB: Ensemble, Sender, Sync oder Tonformat falsch'); sys.exit(0 if ok else 1)"
      $D/b/dabtest $T/data/dab_melbourne_9A_2048k.cu8 2>/dev/null | python3 -I -c "
import sys,re; t=sys.stdin.read(); m=re.search(r'audio frames=(\d+).*rms=(\d+)', t)
ok=m and int(m.group(1))>100000 and int(m.group(2))>100
print('   OK   Ton dekodiert (%s Abtastwerte, RMS %s)'%(m.group(1),m.group(2)) if ok else '   FAIL DAB: kein Ton'); sys.exit(0 if ok else 1)"
      # calibration source: the recording shifted by +2500 Hz must show 2500 Hz more correction
      C0=$($D/b/dabtest $T/data/dab_melbourne_9A_2048k.cu8 2>/dev/null | grep STATE | sed 's/.*"corr":\(-*[0-9]*\).*/\1/')
      C1=$($D/b/dabtest $T/data/dab_melbourne_9A_2048k.cu8 2500 2>/dev/null | grep STATE | sed 's/.*"corr":\(-*[0-9]*\).*/\1/')
      echo "   Frequenzkorrektur: Aufnahme $C0 Hz, um +2500 Hz verschoben $C1 Hz (Differenz $((C1-C0)) Hz)"
      [ $((C1-C0-2500)) -le 40 ] && [ $((C1-C0-2500)) -ge -40 ] || { echo "   DAB KORREKTUR FAIL"; exit 1; } ;;
    ism)
      host_tools
      D=$(stage ism common.h fifo_writer.h fifo_writer.cpp); cp $T/ism/feed.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/feed $D/feed.cpp $D/fifo_writer.cpp -pthread
      rm -f $D/fifo; mkfifo $D/fifo
      $H/rtl_433/src/rtl_433 -r cu8:$D/fifo -s 250k -F json -M level -C si 2>/dev/null > $D/out.json &
      sleep 0.3; $D/feed $D/fifo $T/data/nexus_433.92M_250k.cu8 $T/data/acurite3n1_433.92M_250k.cu8 2>/dev/null; wait
      python3 -I -c "
import json,sys
for l in open(sys.argv[1]):
  o=json.loads(l); print('  ',{k:o[k] for k in o if k in ('model','id','channel','temperature_C','humidity','wind_avg_km_h','battery_ok')})" $D/out.json
      python3 -I -c "
import json,sys
got=[json.loads(l) for l in open(sys.argv[1]) if l.strip()]
want=[('Nexus-TH',201,'temperature_C',29.4),('Acurite-3n1',7992,'temperature_C',-0.944)]
miss=[w for w in want if not any(o.get('model')==w[0] and o.get('id')==w[1] and abs(o.get(w[2],1e9)-w[3])<0.05 for o in got)]
print('   OK   beide Sensoren mit Kennung und Temperatur' if not miss else '   FAIL fehlt: %s'%miss); sys.exit(1 if miss else 0)" $D/out.json ;;
    adsb)
      host_tools
      D=$H/adsb; mkdir -p $D/json; rm -rf $D/json/* $D/fifo; mkfifo $D/fifo
      $H/dump1090/dump1090 --ifile $D/fifo --iformat UC8 --write-json $D/json --write-json-every 1 --quiet --lat 37.5 --lon 15.0 >/dev/null 2>&1 &
      sleep 0.3; python3 -I $T/adsb_pace.py $T/data/adsb_modes1_2400k.cu8 $D/fifo 4800000 & sleep 2
      python3 -I -c "
import json,sys; a=json.load(open(sys.argv[1]))
for x in a['aircraft']: print('  ',{k:x.get(k) for k in ('hex','flight','alt_baro','gs','track','lat','lon')})
ok=any(x.get('hex')=='4d2023' and (x.get('flight') or '').strip()=='AMC421' and abs(x.get('lat',0)-36.956)<0.01 and abs(x.get('lon',0)-13.858)<0.01 for x in a['aircraft'])
print('   OK   4d2023 AMC421 mit Position' if ok else '   FAIL 4d2023 AMC421 mit Position nicht dekodiert'); sys.exit(0 if ok else 1)" $D/json/aircraft.json; wait ;;
    aprs)
      host_tools
      D=$H/aprs; mkdir -p $D
      # uncompressed, Mic-E (48 08.25 N 11 34.50 E, 55 kn, 123 deg) and compressed position
      MICE=$(printf 'DO1ABC-7>T8PX25,WIDE1-1:`%s>N!O3>/Hallo' "'")
      PKTS=("DL1ABC-9>APRS,WIDE1-1:!4903.50N/07201.75W-Test 123" "$MICE" "DL2XY>APRS:!/5L!!<*e7>7P[")
      for nz in 0.02 0.15; do
        python3 -I $T/aprs/gen_afsk.py $D/a$nz.raw $nz "${PKTS[@]}"
        N=$($H/multimon/multimon-ng -q -t raw -A $D/a$nz.raw 2>/dev/null | grep -c "^APRS: " || true)
        echo "   Rauschen $nz: $N von ${#PKTS[@]} Paketen"
        [ "$N" = "${#PKTS[@]}" ] || { echo "   APRS FAIL"; exit 1; }
      done
      $H/multimon/multimon-ng -q -t raw -A $D/a0.15.raw 2>/dev/null | sed 's/^/     /' ;;
    sstv)
      # PySSTV test card over FM (ISS) and USB (shortwave) -> AnalogRx audio tap -> Robot36 decoder
      D=$(stage sstv dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      python3 -I $T/sstv/gen_sstv.py $D
      mkdir -p $D/java/stub/android/graphics $D/java/out
      cp $T/sstv/stubs/*.java $D/java/stub/android/graphics/
      javac -nowarn -d $D/java/out $D/java/stub/android/graphics/*.java $ROOT/app/src/main/java/xdsopl/robot36/*.java $T/sstv/SstvTest.java
      for m in robot36 martin1 pd120 scottie1; do
        for mod in fm usb; do
          $D/tap $D/$m.f32 $D/$m-$mod.f32 $mod 25
          r=$(java -cp $D/java/out SstvTest $D/$m-$mod.f32 $D/$m-$mod.ppm)
          report "$m über $mod: $r · " python3 -I $T/sstv/compare.py $D/${m}_ref.png $D/$m-$mod.ppm
        done
      done ;;
    apt)
      D=$(stage apt dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      python3 -I $T/apt/gen_apt.py $D 240
      mkdir -p $D/java
      javac -nowarn -d $D/java $ROOT/app/src/main/java/app/pocketspectra/apt/*.java $T/apt/AptTest.java
      report "WAV 11025 Hz: " java -cp $D/java AptTest $D/apt_11025.wav $D/refA.pgm $D/refB.pgm $D/dec_wav.pgm
      for snr in 30 15; do
        $D/tap $D/apt_48k.f32 $D/apt_fm$snr.f32 fmw $snr
        report "FM ±17 kHz, SNR $snr dB: " java -cp $D/java AptTest $D/apt_fm$snr.f32 $D/refA.pgm $D/refB.pgm $D/dec_fm$snr.pgm
      done ;;
    lrpt)
      M=$ROOT/third_party/meteor_decode
      for r in meteor_demod meteor_decode; do
        [ -x $H/$r/$r ] || { cmake -S $ROOT/third_party/$r -B $H/$r -DENABLE_TUI=OFF -DCMAKE_BUILD_TYPE=Release >/dev/null && cmake --build $H/$r -j >/dev/null; }
      done
      gcc -O2 -I$M -o $H/lrpt_gen $T/lrpt/lrpt_gen.c $M/ecc/descramble.c $M/ecc/viterbi.c $M/utils.c -lm
      D=$H/lrpt; mkdir -p $D
      for esn0 in 15 8; do
        $H/lrpt_gen $D/sig$esn0.u8 20 $esn0 2>/dev/null
        $H/meteor_demod/meteor_demod --bps 8 -s 250000 -B -q -o $D/sig$esn0.s $D/sig$esn0.u8
        $H/meteor_decode/meteor_decode -B -o $D/out$esn0.bmp $D/sig$esn0.s > $D/dec$esn0.txt 2>&1 || true
        python3 -I $T/lrpt/check.py $D/dec$esn0.txt "Es/N0 $esn0 dB"
      done ;;
    pager)
      host_tools
      D=$(stage pager dsp.h dsp.cpp analog_rx.h analog_rx.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/pager/tap_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/tap_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      for baud in 512 1200 2400; do
        python3 -I $T/pager/pocsag_gen.py $D/p$baud.cu8 1234567 3 "Hallo Pocket Spectra $baud Baud" $baud 250000
        rm -f $D/fifo; mkfifo $D/fifo
        $H/multimon/multimon-ng -q -t raw -a POCSAG512 -a POCSAG1200 -a POCSAG2400 -a FLEX -e -u -C DE $D/fifo > $D/out$baud.txt 2>&1 &
        sleep 0.2; $D/tap $D/p$baud.cu8 $D/fifo 250000 2>/dev/null; wait
        echo "   $(cat $D/out$baud.txt)"
        grep -q "Address: 1234567 .*Hallo Pocket Spectra $baud Baud" $D/out$baud.txt || { echo "   FAIL POCSAG $baud: Text nicht empfangen"; exit 1; }
      done
      echo "   OK   POCSAG 512/1200/2400: Adresse und Text" ;;
  esac
done

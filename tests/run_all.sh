#!/bin/bash
# Host tests for all signal paths of Pocket Spectra, using the app's own native code
# (copied next to stub headers for AAudio/Android log) and host builds of the decoders.
#   dsp    synthetic FM stereo / NFM / AM / SSB / squelch through AnalogRx; CB FM (+-2 kHz) at the level of 5 kHz FM,
#          its 10 kHz filter against the neighbour channel
#   dab    real DAB+ recording (Melbourne 9A) through DabRx + welle.io
#   ism    real sensor recordings through FifoWriter -> rtl_433
#   adsb   real Mode-S recording, live-paced through a FIFO -> dump1090
#   spur   spur filter: comb lines of a switching supply found, real stations not; notches in the channel
#          raise the SINAD of NFM/AM/UKW, leave clean signals and the channel centre untouched; the
#          factory calibration (spur_cal) finds the stick's own lines in a sweep and loses no station
#   tunerfilter  width of the tuner's IF filter: the mirror of the driver's steps and its centred IF
#          against the bundled r82xx_set_bandwidth() itself, its IF and the lowest stick centre (PLL limit), and the
#          width each function asks for;
#          the SNR noise floor of WfmMonitor only inside the filter
#   nr     noise reduction: tone in noise, clean tone, bypass
#   wfm    UKW: automatic filter width against neighbours, stereo blend, carrier offset for the calibration
#   snr    global SNR display: true in-channel SNR of FM/AM stations vs. the shown value
#   tone   tone squelch: CTCSS (all 50 tones) and DCS (104 codes, both polarities) in speech and noise, NFM path;
#          hum on a carrier (100 Hz, 133.3/200 Hz, tens of Hz of deviation) is no tone
#   scan   scanner automatic squelch: noise / carrier / speech detection (NFM quieting, AM coherence)
#   search the searches' spectrum (search_spectrum.h): a tone in its bin at its level at several rates, mean and
#          maximum of a burst, a retune during a dwell drops it, noise spread against the display spectrum, cost
#   perf   computing load of every path and a 10-minute UKW long run (memory, audio continuity)
#   afc    automatic fine tuning: AM, AM-Sync, NFM, CW off-frequency, noise, neighbour channel
#   cw     own Morse keyer (speeds, shaped edges, jitter, stretched spacing) on a carrier -> AnalogRx CW ->
#          CwDecoder: texts with prosigns, speed changes, tone beside the pitch, neighbour, noise sweep,
#          noise alone. cw_file replays a recording the same way (recordings not included)
#   sonde  own RS41 radiosonde transmitter (GFSK, scrambled frames, GPS) -> AnalogRx NFM -> Rs41Decoder
#          Reed-Solomon: frames published from real sondes, byte errors, bursts, noise sweep with/without; the sweep with
#          the correction and the fine tuning also at 240 kS/s (the input in "Fokus")
#   sonde_dfm  own Graw DFM transmitter (DFM-09/17/06: Hamming, interleaving, Manchester, serial over several
#          frames) -> channel filter + discriminator -> DfmDecoder; lost and damaged frames, noise, filter width
#   sonde_m10  own Meteomodem M10 transmitter (Trimble/Gtop frames, checksum and coding against the reference
#          tables) -> M10Decoder; noise over sample rate and filter width
#   sonde_m20  own Meteomodem M20 transmitter -> M20Decoder; M10 and M20 do not take each other's frames
#   sonde_types  the transmitters of RS41, DFM, M10, M20 at 240 kS/s -> AnalogRx with all sonde decoders: type and
#          serial per frame, no frame starts on other types or noise, frame starts and frames over the filter width
#   vdl2   own VDL2 transmitter (AVLC/ACARS, HDLC, RS interleave, header FEC, scrambler, D8PSK) -> Vdl2Decoder,
#          at 1.92 MS/s and at 240 kS/s (the input in "Fokus") with a noise sweep at both
#   tetra  own TETRA base station (SYNC/SYSINFO, RCPC, interleaving, scrambling, pi/4-DQPSK) -> TetraDecoder (network display),
#          also at 240 kS/s (the input in "Fokus" on one carrier)
#          then voiceauto: the automatic choice of the digital voice mode (voice_auto.h): each mode alone through AnalogRx at
#          240 kS/s picks only itself (cross-mode matrix: DMR repeater and late entry, dPMR, NXDN48, NXDN96, D-STAR, YSF,
#          M17), noise, analog FM and a bare carrier give nothing, own TETRA main carrier and TETRA Direct Mode
#          transmitters (DM synchronization and normal bursts), Tetrapol and P25 give their system type only and stay
#          silent, a sequence of modes on one channel is found in turn, NXDN alone finds the rate, the 8 kHz filter of
#          the 6.25 kHz modes against the 12.5 kHz channel; the FM fallback (the filter set again as the app does):
#          speech-like analogue FM (low deviation, CTCSS and DCS, the tone found; hit rates over 8 runs at the edge)
#          plays as FM, back soon after a 60/120 ms fade or a filter set again, no noise at the end of a call, data or
#          DMR after a short gap never as FM, a retune ends it at once, right after P25/Tetrapol/TETRA DMO it plays;
#          continuous 2FSK/4FSK, POCSAG-, FLEX- and GMSK-like data, AFSK, data bursts on a carrier, bursts and a bare
#          carrier with noise up to 1.2 (the carrier quiets the discriminator too little), every voice mode and
#          TETRA/Tetrapol/P25 never do, FM-DMR-FM on one channel and DMR right after FM, manual choices never;
#          computing cost of detecting
#   tetrapol  own Tetrapol base station (D_SYSTEM_INFO in HDLC/DU, multi-block frames, CRC, convolutional code, UHF
#          interleaving and precoding, scrambling, GMSK) -> AnalogRx NFM 12.5 kHz -> TetrapolDecoder: frames published
#          with tetrapol-kit, all fields, offset, clock, polarity, SCR, BSC mode; paging, RACH answers, signalling and
#          voice frames dropped before decoding; noise table, noise alone, the other digital signals against every
#          decoder (TETRA, P25, DMR from dmr_test --samples, dPMR, D-STAR, YSF, M17), random input
#   p25    own P25 phase 1 transmitter (sync, NID with the published BCH generator matrix, status symbols, TSBKs with
#          trellis, interleaving and CRC; C4FM) -> AnalogRx NFM 12.5 kHz -> P25Decoder: TSBKs published with SDRTrunk,
#          site broadcasts exact, offset, clock, polarity; grants, registrations, affiliations, vendor and protected
#          blocks dropped by opcode, voice/data carriers only counted; noise table, noise alone, all other signals
#   tetravoice  own TETRA transmitter with speech (OpenACELP's encoder, channel coding, bursts of a Direct Mode radio,
#          a repeater and a base station; pi/4-DQPSK) -> TetraVoice: who calls whom, network, slot, speech complete at
#          offsets and noise steps, late entry, stolen half slots, encrypted calls silent, noise and an idle base
#          station give nothing; one file of 16-bit speech at 8 kHz as an argument replaces the synthetic voice
#   mpt1327  own MPT1327 transmitter (codewords with the (63,48) check bits and parity, CCSC with its completion
#          sequence, control channel slots with displacing data codewords, SYNT messages with DCSC; 1200 bit/s FFSK)
#          -> audio and AnalogRx NFM 12.5 kHz -> Mpt1327Decoder: lock, system identity code, message types, good and
#          bad codewords exact; offset, clock, pre-emphasis, bit errors, fade, samples stopping; noise table (its edge also
#          at 1.92 MS/s against 240 kS/s), noise alone, AFSK, random input.
#          mpt1327_file replays a recording the same way (recordings not included)
#   hdlc4800  own transmitter of 4800 bit/s HDLC data (X.25 FCS of the packet test transmitter, bit stuffing, NRZI;
#          phase modulation with a 68 degree step or FSK; a frame every 60 ms or bursts on a 60 ms grid from many
#          senders) -> AnalogRx NFM 12.5 kHz -> Hdlc4800Decoder: frames counted once, lengths, grid, frames/s, SNR;
#          offset, clock, phase step, bad FCS, random times; SNR table (its edge also at 1.92 MS/s); noise, carrier, analog FM, POCSAG, AFSK and
#          G3RUH packet, MPT1327, D-STAR, YSF, M17, dPMR, P25, Tetrapol, TETRA and DMR give no frame.
#          hdlc4800_file replays a recording the same way and prints counts only (recordings not included)
#   wmbus  own Wireless M-Bus transmitter (EN 13757-4 frame formats A and B with their CRC, mode T1 3-of-6 and
#          mode C1 NRZ, 2-FSK 100 kchip/s at 1.2 MS/s) -> WmbusRx: telegrams counted once, mode, CRC, SNR; the
#          record for the app has counts only (no meter identity); bad CRC, offset +-30 kHz, shift 40-80 kHz,
#          inverted, chip rate +-2/5/10 %, u8 input, format B over 127 octets, a stop mid-telegram leaves the
#          readers empty; sensitivity table; random 2-FSK, preamble alone, SRD
#          sensors, carrier, G3RUH packet, MPT1327 and 2 min of noise give no telegram (t full: 10 min).
#          wmbus_file replays a recording (or standard input) the same way and prints counts only
#   iridium own Iridium-like transmitter at 2.4 MS/s (carrier preamble, unique word, random DQPSK 25 ksym/s, RRC 0.4;
#          simplex 20.32 ms and duplex 8.28 ms bursts on the 90 ms frame and the 41.667 kHz raster) -> IridiumRx: bursts
#          counted once, length, width, centre, SNR, carrier preamble, frame grid, channels, raster fit and offset (Doppler),
#          u8 input; traffic of the form measured on a stick (sparse low satellites); sensitivity table; timing jitter
#          and clock; Iridium-shaped bursts at random times, TETRA (uplink bursts and downlink), DMR, GSM-like bursts,
#          FSK pager, carriers and 2 min of noise are not recognised (t full: longer table and an hour of noise).
#          iridium_file replays a recording (or standard input) and prints counts only
#   atv    own television transmitter (625 lines PAL, 525 lines NTSC, interlaced or not, colour bars and grey steps,
#          sound carrier; FM with pre-emphasis, AM with vestigial sideband) -> AtvRx/Cvbs: standard, polarity,
#          colours, place and steadiness of an edge, sound carrier and tone, tuning error, clock; FM table over
#          the carrier to noise ratio, AM with a stick's 2.4 MS/s, noise alone gives no picture
#   ts     transport stream player (ts_demux.h, ts_decode.h, ts_player.h) on three small streams made with ffmpeg
#          (MPEG-2 with layer II, H.264 with AAC in ADTS, H.265 with AAC in LATM): names, sizes, colours, the tone;
#          two programmes, scrambled packets, missing and wrong bytes; in bursts at real pace: sound and pictures in time
#   dvbs   DVB-S/S2: every LDPC and BCH code of S2 and T2, Reed-Solomon; symbols made by gr-dtv and leandvbtx;
#          own transmitter (dvbs_tx.h) with offset, clock error, phase noise and mirrored band -> DvbsRx: symbol rate
#          found or given, every packet compared; table over Es/N0; noise alone gives no lock (dvbs_test table: longer)
#   dvbt   own DVB-T transmitter (packets, dispersal, RS, interleavers, convolutional code, pilots, TPS, 2K and 8K,
#          hierarchical modes, narrow channels) -> DvbtRx: every packet compared; tuning and clock error, echoes up
#          to 80 % of the guard interval, change of the sender, C/N against the standard's values, noise alone
#   dvbt2  own DVB-T2 transmitter (dvbt2_tx.h) -> DvbT2Rx: cells per symbol against the standard's tables; every packet
#          compared for FFT 1K to 32K, guard intervals, PP1 to PP8, QPSK to 256-QAM, T2-Lite, several PLPs, FEF;
#          clocks 100 ppm off, echoes, noise and a carrier alone (dvbt2_test sens, load, all: longer);
#          two short signals of GNU Radio's transmitter (vectors/, made by grdtv_tx.py)
#   dmr    own DMR repeater transmitter (two slots, LC header/terminator, voice superframes with EMB and
#          embedded LC) -> DmrDecoder, also at 240 kS/s; late entry, encrypted calls, 20 s calls with clock
#          offset and noise; speech output (voice_out.h): gaps, clicks, images against the former output
#   mbelib the speech synthesis (third_party/mbelib, local patch): two frames of the lowest pitch in a
#          row must not read past the amplitude table, nor may random frames through every decoder the
#          app uses (AMBE+2 frame and 49 bits, D-STAR's AMBE, IMBE) (ASan/UBSan)
#   dpmr   own dPMR transmitter (header with FS1, FS2 frames, CCH with IDs, channel code, AMBE frames, end with
#          FS3) -> DpmrDecoder: sensitivity table 20-8 dB, noise/analogue FM/DMR/random 4FSK give no frame
#   nxdn   NXDN against NXDN TS 1-A (FSW, scrambler, LICH table, CRCs, convolutional code, puncturing,
#          interleaving, the EHR and EFR vocoder test frames through mbelib); own NXDN48/NXDN96 transmitter (header,
#          SACCH superframes with VCALL, VCH, FACCH1, TX_REL, control channel with SITE_INFO) -> NxdnDecoder:
#          IDs, RAN, AMBE frames bit-exact at noise levels, both polarities, late entry, full rate
#          calls (EFR) bit-exact and the test tone out of mbelib, encrypted calls muted (also on late
#          entry), hang time IDLE and repeated TX_REL start no call, retuning; noise, random
#          4FSK, the other rate and the recordings of the DMR and dPMR test transmitters start nothing; u8 I/Q
#          through AnalogRx NFM with a table over the frequency offset
#   dstar  own D-STAR transmitter (header with code, interleaver, scrambler and CRC; voice frames with slow
#          data: text, header again, NMEA and D-PRS lines; GMSK) -> AnalogRx NFM -> DstarDecoder behind the
#          signalling sink: all fields, late entry, end, offset, both polarities, clock off, bit errors, noise
#          table, noise alone; constants against the references' tables; DMR and dPMR signals must not start it;
#          the voice bits of every frame reach the codec callback in mbelib's layout (dsd-fme's table), with the
#          header and on late entry, none of fast data or of a header marked as data
#   ysf    own System Fusion transmitter (FICH with Golay and code, data channels with whitening and CRC;
#          header, V/D mode 1 and 2, Voice FR, terminator; C4FM) -> AnalogRx NFM -> YsfDecoder: callsigns,
#          late entry, offset, half deviation, clock off, bit errors, noise table, noise alone; DMR, dPMR and
#          D-STAR signals must not start it; known voice frames of V/D mode 1 and 2 and Voice FR, coded with
#          MMDVMHost's tables, reach the codec callback unchanged (also on late entry), none of Data FR or of
#          a frame whose FICH fails. dv_file replays a recording through both (none included)
#   p25voice  the voice data units printed in TIA-102.CAAA-E (1011 Hz tone, interference pattern) and own P25
#          calls (HDU, LDU1/2, TDU, TDULC with their codes; C4FM) -> P25VoiceDecoder: speech bit-exact and through
#          mbelib a tone of 1011 Hz, IDs, late entry, encrypted calls silent, a lost NID, end, noise steps; noise
#          and random 4FSK give nothing
#   p25p2  scrambler and I-ISCH against OP25's; own P25 phase 2 transmitter (both time slots, 4V/2V bursts with
#          encryption sync, SACCH/FACCH with RS and CRC, scrambling; H-DQPSK) -> P25Phase2Decoder, never told WACN,
#          system ID and NAC: it finds them, from speech or from one MAC PDU; IDs, voice bits through mbelib, late
#          entry, encrypted calls silent, change of channel and site, noise steps; noise and random symbols give nothing
#   freedv codec2's own FreeDV transmitter (1600, 700C, 700D, 700E) and RADE V1/V2 signals (tests/data) -> noise, frequency offset, fading ->
#          FreedvReceiver and AnalogRx USB: mode found, speech without gaps, text, retune, weak input; noise gives nothing
#   m17    constants against the M17 specification and libm17's vectors; own M17 transmitter (LSF,
#          stream frames with LICH, Codec 2 speech from codec2's encoder) -> AnalogRx -> M17Decoder
#          -> codec2: payload bit-exact, speech as codec2's decoder, late entry, noise sweep,
#          offsets, polarity, no wrong callsigns, noise and DMR/dPMR without M17 calls
#   aprs   AFSK1200 test transmitter -> multimon-ng -A (APRS mode) at two noise levels; the same packets on an NFM
#          carrier through AnalogRx's discriminator tap at 1.92 MS/s and 240 kS/s (the input in "Fokus"), noise sweep
#   bpsk   BPSK telemetry of satellites: a packet received from AO-73 (soft symbols from the tests of gr-satellites)
#          gives the 256 bytes in it; own transmitter of AO-40 FEC and AX.25 frames (plain and G3RUH, 1200 to 9600 Bd)
#          with offset, Doppler, clock error and noise -> AnalogRx -> decoder; noise and carriers give nothing.
#   packet own 9600 Bd packet transmitter (AX.25, CRC, bit stuffing, NRZI, G3RUH scrambler, FSK) -> AnalogRx
#          NFM 20 kHz -> PacketDecoder: frames byte for byte, shared flags, offset, inverted, clock off,
#          bad CRC, noise sweep (also at 240 kS/s, the input in "Fokus"), filter widths, noise alone; the same bits must decode in multimon-ng's
#          FSK9600 (independent scrambler and CRC). packet_file replays a recording (not included)
#          packet_fec_test: FX.25 (all 11 tags) and IL2P (with and without CRC, both FEC levels) from an own transmitter
#          with as many wrong bytes as they correct and one more; at 9600 and 1200 Bd through AnalogRx: once each, noise
#          table against plain AX.25, deviation and pre-emphasis, noise alone
#   hfpacket own 300 Bd packet transmitter (AX.25, CRC, bit stuffing, NRZI, two tones 200 Hz apart) in USB -> AnalogRx
#          audio tap -> HfPacketDecoder: frames byte for byte, tuning and baud error, tones the other way round, a weak
#          tone, bad CRC, noise sweep (also at 1.92 MS/s); noise and a carrier give no frame, no frame comes twice;
#          FX.25 and IL2P at 300 Bd: the receivers' bits through the C++ decoder, noise alone
#   engine USB ring buffer, the R820T's lowest stick centre, stall watchdog, hung-stick close and reconnect (fake driver), rtl_tcp source (fake server), raw recording + playback, WAV;
#          HackRF One / rad1o (fake libhackrf): USB IDs against libhackrf, every function's rate from a multiple >= 2 MS/s,
#          the decimation filter (flat to 0.42, 60 dB from 0.58 of the rate), stations kept and signals outside not folded
#          in (1.92 MS/s, Fokus), the centre line removed, gain table, ppm, the ADC's clipping in the level, a lost
#          device, no transmit function of libhackrf anywhere in the app's native code; the same through the engine;
#          DECT band occupancy (dect.h): own DECT-like GFSK bursts on chosen carriers and slots at chosen levels in noise ->
#          slots per frame, share of time, level, floor, double slots, adjacent slots, a strong carrier beside, a burst under
#          way at a retune; through the fake HackRF a strong carrier outside the window; no demodulator, decoder or recording
#          in its code; in the engine its rate, its window after a retune and no raw recording in the mode
#   apt    own NOAA APT encoder: WAV import and wide FM through AnalogRx -> AptDecoder
#   lrpt   own LRPT link-layer transmitter (RS, scrambler, K=7 code, QPSK 72k, Doppler) as
#          u8 I/Q at 250 kS/s -> meteor_demod -> meteor_decode: sync, Viterbi and RS must succeed
#   rds    own RDS encoder (0A/2A/4A) in an FM stereo multiplex -> AnalogRx -> RdsDecoder
#   ais    own AIS transmitter (real AIVDM payloads, HDLC, NRZI, GMSK) on both channels -> AisRx
#   acars  own ACARS transmitter (ARINC 618 frames, MSK on AM, both tone conventions) -> AcarsRx
#   fax    own radiofax transmitter (start tone, phasing, chart, stop tone) in USB -> AnalogRx audio tap -> FaxDecoder:
#          clock error with slant correction, tuning error, manual start in the middle, noise, false starts; the clean
#          picture and SNR 5 dB at 1.92 MS/s and 240 kS/s (the input in "Fokus")
#   pager  synthetic POCSAG 512/1200/2400 -> AnalogRx NFM + PCM tap -> multimon-ng
#          wideband: two POCSAG channels in one stick window -> MultiNfm -> one multimon-ng each, the
#          stick's centre moved in between; a channel without a signal decodes nothing
#   selcall tone signalling: DTMF, the five-tone sets (ZVEI1/2/3, DZVEI, PZVEI, CCIR, EEA, EIA) and the dual
#          tones from an own transmitter -> AnalogRx NFM -> PCM tap into one FIFO per set -> one multimon-ng
#          each, as the radio runs them; two noise levels, a bare carrier gives no line, audio unchanged;
#          a decoder restarted on its FIFO gets the tap again without the engine being told
#   ft8    own FT8/FT4 transmitter (messages coded by ft8_lib's encoder, GFSK) on a USB carrier -> AnalogRx
#          -> audio tap -> Ft8Rx (12 kHz, time slots by a simulated clock) -> ft8_lib: several stations per
#          slot, noise sweep (also at 240 kS/s, the input in "Fokus"), empty band, wrong clock, consecutive slots,
#          lost samples. ft8_file replays a
#          recording of a slot the same way (tests/ft8/compare.py against WSJT-X lists; recordings not included)
#   wspr   own WSPR transmitter: coder against a published transmission, the three kinds of messages, noise from -20
#          to -32 dB with drift, noise alone, a full band, one slot over USB carrier -> AnalogRx -> Ft8Rx
#   js8    transmissions of JS8Call (tests/js8/vectors.txt, made with its own source code), all four speeds: every
#          frame, noise sweep, noise alone, a band with all speeds at once over USB carrier -> AnalogRx -> Ft8Rx,
#          with a gap in the samples and a clock that is off
#   q65    coder against transmissions of WSJT-X (tests/q65/vectors.txt, made with its q65sim), own transmitter: all 17
#          slot lengths and submodes, noise and Doppler tables, averaging over several slots, two stations taking turns,
#          90 min of noise, three slots over USB carrier -> AnalogRx -> Ft8Rx
#   msk144 own MSK144 transmitter, frames compared with those of WSJT-X (tests/msk144/vectors.txt): every kind of message
#          with offsets up to 190 Hz, pings of 50 to 500 ms in noise, 10 min of noise alone, short messages with known and
#          unknown callsigns, USB carrier -> AnalogRx -> Ft8Rx, time stamps after a gap
#   fst4   FST4 and FST4W: coder and messages against transmissions made with WSJT-X (tests/fst4/vectors.txt), own
#          transmitter with noise around the limit for slots of 15 s to half an hour, noise and carriers alone, a full
#          band, slots over USB carrier -> AnalogRx -> Ft8Rx
#   lora   own LoRa transmitter (all SF 7-12, BW 62.5-500 kHz, CR 4/5-4/8, header, CRC, low data rate mode) -> LoraRx at
#          2 MS/s: every combination and length, several networks at once, frequency and clock error, broken CRC and
#          header, sensitivity table; noise, a carrier and FSK give no packet.
#          lora_file replays a recording the same way; it prints the bytes only when asked (recordings not included)
#   rtty   own RTTY transmitter (ITA2 with shifts, start/stop bits, two-tone FSK) in USB -> AnalogRx audio tap ->
#          RttyDecoder: 45.45/170 and 50/450, polarity, tuning and baud error, weak or fading tone, noise sweep,
#          noise only and a carrier give no text; the plain signal and two noise levels at 1.92 MS/s and 240 kS/s
#   psk    own PSK31 transmitter (Varicode, shaped reversals) in USB -> AnalogRx audio tap -> PskDecoder: PSK31/63/125,
#          tuning and baud error, drift, fading, a second signal beside it, noise sweep; noise, a carrier and idle give no text
#   olivia own Olivia and Contestia transmitter (Walsh functions by formula) the same way -> OliviaDecoder: kinds from
#          8/250 to 32/1000, tuning and clock error, drift, fading, noise sweep; noise, a carrier and a lone tone give no text
#   hell   own Hellschreiber transmitter the same way -> HellDecoder, the printed strip read by comparing it with the
#          font: Feld-Hell, Slow-Hell, X5, FSK-Hell and Hell 80, tuning and clock error, fading, noise; noise prints nothing
#   mfsk   own MFSK transmitter (varicode, convolutional code, pictures as FM) the same way -> MfskReceiver: MFSK8 to 64,
#          tuning and clock error, drift, fading, colour and grey pictures, MFSK32 text with an MFSK64 picture between,
#          a picture cut short, noise sweep; 10 min of noise, a carrier and idle give no text
#   domino own DominoEX and Thor transmitter the same way -> DominoDecoder: kinds from DominoEX 8 to Thor 50x1, tuning and
#          clock error, drift, fading, echo, a carrier in the signal, second text, noise sweep; noise and a carrier give no text
#   mt63   own MT63 transmitter (64 carriers, Walsh functions by formula) the same way -> Mt63Decoder: 500, 1000 and
#          2000 Hz, both interleaves, tuning and clock error, drift, fading, a notch through the signal, a carrier on
#          it, crashes of static, noise sweep; noise, a carrier and idle give no text
#   navtex own NAVTEX transmitter (SITOR-B, 7-unit code, phasing) the same way -> NavtexDecoder: tuning and baud error,
#          tones reversed, weak tone, gaps, short phasing, noise sweep; noise, a carrier and phasing give no text
#   dcf77  own DCF77 transmitter (time code from UTC, 15 % reductions, phase modulation) at 240 kS/s -> AnalogRx
#          CW, raw audio tap -> Dcf77Decoder: year/month ends, 29 February, CET/CEST changes, leap second,
#          ±20/50 Hz off, fading, impulses, loss and return, sample clock error, weak signal; noise and a plain
#          carrier give no time
# Usage: tests/run_all.sh [dsp dab ism adsb pager]
set -e -o pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$ROOT/tests; APP=$ROOT/app/src/main/cpp; H=$ROOT/build/host
TESTS=${*:-dsp wfm snr tone scan spur search tunerfilter perf nr afc sonde sonde_dfm sonde_m10 sonde_m20 sonde_types vdl2 dmr dpmr nxdn rds ais acars engine dab ism adsb pager aprs sstv apt lrpt ft8 wspr js8 q65 msk144 fst4 cw packet hfpacket bpsk dstar ysf m17 fax freedv rtty psk olivia hell mfsk domino mt63 navtex dcf77 tetra tetrapol p25 p25voice p25p2 tetravoice mpt1327 hdlc4800 wmbus iridium lora mbelib selcall atv ts dvbs dvbt dvbt2}
mkdir -p $H

stage() { # dir files... -> copies app sources + stubs into build/host/<dir>
  local d=$H/$1; shift
  mkdir -p $d/android; cp $T/android/log.h $d/android/
  for f in "$@"; do cp $APP/$f $d/; done
  echo $d
}

# The libraries behind ts_decode.cpp as one archive, with the app's options: libmpeg2, and mpg123 and faad2 of
# welle.io. Prints its path; built once for the tests ts and engine.
TS_INC="-I$ROOT/third_party/xdsopl-ldpc -I$ROOT/third_party/libmpeg2/include -I$ROOT/third_party/welle.io/src/libs/mpg123/include -I$ROOT/third_party/welle.io/src/libs/faad2/include"
ts_libs() {
  local o=$H/tslibs M=$ROOT/third_party/libmpeg2 L=$ROOT/third_party/welle.io/src/libs f
  if [ ! -f $o/libts.a ]; then
    rm -rf $o; mkdir -p $o/a
    ( cd $o/a
      gcc -O2 -w -I$M/pocketspectra -I$M/include -I$M/libmpeg2 -c $M/libmpeg2/*.c
      for f in parse frame format dct64 equalizer id3 icy icy2utf8 optimize readers tabinit libmpg123 lfs_wrap index layer1 layer2 layer3 dither feature synth synth_real ntom synth_8bit synth_s32 stringbuf; do
        gcc -O2 -w -DOPT_GENERIC -DHAVE_CONFIG_H -I$L/mpg123 -I$L/mpg123/include -c $L/mpg123/libmpg123/$f.c -o mpg_$f.o
      done
      gcc -O2 -w -DHAVE_CONFIG_H -I$L/mpg123 -I$L/mpg123/include -c $L/mpg123/compat/*.c
      for f in $L/faad2/libfaad/*.c; do gcc -O2 -w -DHAVE_CONFIG_H -I$L/faad2 -I$L/mpg123 -I$L/faad2/include -I$L/faad2/libfaad -I$L/faad2/libfaad/codebook -c $f -o faad_$(basename $f .c).o; done
      ar rcs ../new.a *.o && mv ../new.a ../libts.a ) 1>&2 || return 1
  fi
  echo $o/libts.a
}

# The receiver behind AnalogRx and the decoders at its sinks: compiled once per flag set into
# build/host/rx/<name>-<key>/rx.a, its files side by side, and linked by every test that used to
# compile all of them for itself (a quarter of the whole run's time). The key is a checksum over the
# sources, the headers, the stubs, the flags and the compiler's version: a later run builds the
# library again only when one of them changed. It is built beside its place and moved there when
# complete, so two runs at once do not see each other's half. The tests stage the same headers.
RXLIB="dsp analog_rx pager_multi spur_filter cw noise_reduction rs41 sonde_fsk dfm m10 m20 vdl2 dmr dpmr nxdn rds fifo_writer tetra tetrapol p25 p25_voice p25p2_voice dstar ysf m17 packet packet_fec mpt1327 hdlc4800 tetra_dmo tetra_speech tetra_voice voice_auto bpsk"
ASAN="-O2 -g -fsanitize=address,undefined -fno-omit-frame-pointer"
rxlib() { # name flags... -> prints the library's path (nothing when it did not build)
  local n=$1 f key d tmp; shift
  key=$({ g++ --version; echo "$@"; cat $T/android/log.h $T/dsp/audio_out.h $APP/*.h; for f in $RXLIB; do cat $APP/$f.cpp; done; } | cksum | awk '{print $1 "-" $2}') || return 1
  d=$H/rx/$n-$key
  if [ ! -f $d/rx.a ]; then
    tmp=$d.tmp$$
    rm -rf $tmp; mkdir -p $tmp/android || return 1
    cp $T/android/log.h $tmp/android/ && cp $APP/*.h $tmp/ && cp $T/dsp/audio_out.h $tmp/ || return 1
    for f in $RXLIB; do cp $APP/$f.cpp $tmp/ || return 1; done
    printf '%s\n' $RXLIB | xargs -P "$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)" -I{} g++ "$@" -std=c++17 -I$tmp -I$ROOT/third_party/openacelp/include -c $tmp/{}.cpp -o $tmp/{}.o >&2 || return 1
    ar rcs $tmp/rx.a $(for f in $RXLIB; do echo $tmp/$f.o; done) || return 1
    mv $tmp $d 2>/dev/null || rm -rf $tmp  # another run was first: its library is the same
    [ -f $d/rx.a ] || return 1
  fi
  echo $d/rx.a
}

openacelp() { # folder -> TETRA's speech codec with its encoder (third_party/openacelp) as objects in it
  local f
  for f in bits dec dsp enc tables_tetra; do gcc -w -O2 -I$ROOT/third_party/openacelp/include -c $ROOT/third_party/openacelp/src/oa_$f.c -o $1/oa_$f.o || return 1; done
}

samples() { # dmr|dpmr -> prints the folder with the recordings of that test transmitter, made once per library and test source
  local n=$1 lib d tmp
  lib=$(rxlib plain -O2) && [ -n "$lib" ] || return 1
  d=$(dirname $lib)/samples-$n-$(cksum < $T/$n/${n}_test.cpp | awk '{print $1 "-" $2}')
  if [ ! -f $d/.done ]; then
    tmp=$d.tmp$$
    rm -rf $tmp; mkdir -p $tmp || return 1
    g++ -O2 -std=c++17 -I$(dirname $lib) -o $tmp/${n}_test $T/$n/${n}_test.cpp $lib -pthread >&2 && $tmp/${n}_test --samples $tmp >&2 && touch $tmp/.done || return 1
    mv $tmp $d 2>/dev/null || rm -rf $tmp
    [ -f $d/.done ] || return 1
  fi
  echo $d
}

report() { # label command... -> prints the label and the command's output, fails when the command does
  local l=$1 out rc=0; shift
  out=$("$@") || rc=$?
  echo "   $l$out"; return $rc
}

host_tools() {
  [ -x $H/rtl_433/src/rtl_433 ] || { cmake -S $ROOT/third_party/rtl_433 -B $H/rtl_433 -DENABLE_RTLSDR=OFF -DENABLE_SOAPYSDR=OFF -DENABLE_OPENSSL=OFF -DBUILD_TESTING=OFF >/dev/null && cmake --build $H/rtl_433 --target rtl_433 -j >/dev/null; }
  [ -x $H/multimon/multimon-ng ] || { cmake -S $ROOT/third_party/multimon-ng -B $H/multimon -DX11_SUPPORT=OFF -DPULSE_AUDIO_SUPPORT=OFF -DBUILD_TESTING=OFF >/dev/null && cmake --build $H/multimon -j >/dev/null; }
  [ -x $H/dump1090/dump1090 ] || { rm -rf $H/dump1090 && cp -r $ROOT/third_party/dump1090 $H/dump1090 && make -C $H/dump1090 -j dump1090 RTLSDR=no BLADERF=no HACKRF=no LIMESDR=no SOAPYSDR=no CPPFLAGS="-I$ROOT/scripts/android_stubs" DUMP1090_CFLAGS="-std=c11 -fno-common -w" LIBS_CURSES= >/dev/null; }
}

# real-world recordings without a licence statement are downloaded, not stored in git
for t in ism dab; do case " $TESTS " in *" $t "*) bash $ROOT/scripts/fetch_testdata.sh $t ;; esac; done  # each only its own: ism needs neither NumPy/SciPy nor the DAB download

FAILED=
for t in $TESTS; do
  echo "================ $t"
  # every test in its own shell: a failing one ends there and the others still run; the failed ones
  # are listed at the end. (Not `( ... ) || ...`: in such a list bash ignores set -e inside.)
  set +e
  (set -e
  case $t in
    dsp)
      D=$(stage dsp dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dsp/test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/test.cpp $(rxlib plain -O2) -pthread
      $D/t ;;
    snr)
      D=$(stage snr dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/snr/snr_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/snr_test.cpp $(rxlib plain -O2) -pthread
      $D/t ${SNR_ARGS:-} ;;
    tone)
      D=$(stage tone dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/tone/tone_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/tone_test.cpp $(rxlib plain -O2) -pthread
      $D/t ;;
    nr)
      D=$(stage nr noise_reduction.h noise_reduction.cpp)
      cp $T/nr/nr_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/nr_test.cpp $D/noise_reduction.cpp
      $D/t ;;
    wfm)
      D=$(stage wfm dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/wfm/wfm_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/wfm_test.cpp $(rxlib plain -O2) -pthread
      $D/t ${WFM_ARGS:-} ;;
    scan)
      D=$(stage scan dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/scan/scan_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/scan_test.cpp $(rxlib plain -O2) -pthread
      $D/t ${SCAN_ARGS:-} ;;
    tunerfilter)
      D=$(stage tunerfilter tuner_filter.h wfm_monitor.h common.h)
      cp $T/tunerfilter/main.cpp $D/
      cc -O2 -c -I$ROOT/third_party/rtl-sdr/include -o $D/r82xx.o $ROOT/third_party/rtl-sdr/src/tuner_r82xx.c
      g++ -O2 -std=c++17 -I$D -I$ROOT/third_party/rtl-sdr/include -o $D/t $D/main.cpp $D/r82xx.o
      $D/t ;;
    spur)
      D=$(stage spur dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp spur_cal.h spur_cal.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp spectrum.h spectrum.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/spur/spur_test.cpp $D/
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      g++ -O3 -ffast-math -fno-finite-math-only -std=c++17 -I$D -I$ROOT/third_party/welle.io/src -o $D/t $D/spur_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/pager_multi.cpp $D/spur_filter.cpp $D/spur_cal.cpp $D/cw.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/sonde_fsk.cpp $D/dfm.cpp $D/m10.cpp $D/m20.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/nxdn.cpp $D/rds.cpp $D/spectrum.cpp $D/fifo_writer.cpp $KF/kiss_fft.c -pthread
      $D/t ${SPUR_ARGS:-} ;;
    search)
      D=$(stage search dsp.h dsp.cpp spur_filter.h spur_filter.cpp spectrum.h spectrum.cpp search_spectrum.h search_spectrum.cpp common.h)
      cp $T/search/search_test.cpp $D/
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      g++ -O3 -ffast-math -fno-finite-math-only -std=c++17 -I$D -I$ROOT/third_party/welle.io/src -o $D/t $D/search_test.cpp $D/dsp.cpp $D/spur_filter.cpp $D/spectrum.cpp $D/search_spectrum.cpp $KF/kiss_fft.c -pthread
      $D/t ;;
    perf)
      D=$(stage perf dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp ais_rx.h ais_rx.cpp acars_rx.h acars_rx.cpp spectrum.h spectrum.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/perf/audio_out.h $T/perf/perf_test.cpp $D/
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      g++ -O3 -ffast-math -fno-finite-math-only -std=c++17 -I$D -I$ROOT/third_party/welle.io/src -o $D/t $D/perf_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/pager_multi.cpp $D/spur_filter.cpp $D/cw.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/sonde_fsk.cpp $D/dfm.cpp $D/m10.cpp $D/m20.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/nxdn.cpp $D/rds.cpp $D/ais_rx.cpp $D/acars_rx.cpp $D/spectrum.cpp $D/fifo_writer.cpp $KF/kiss_fft.c -pthread
      $D/t ${PERF_SECS:-600} ;;
    afc)
      D=$(stage afc dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/afc/afc_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/afc_test.cpp $(rxlib plain -O2) -pthread
      $D/t ;;
    cw)
      D=$(stage cw dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h cw.h cw.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/cw/cw_path.h $T/cw/cw_test.cpp $T/cw/cw_file.cpp $D/
      for p in cw_test cw_file; do
        g++ -O2 -std=c++17 -I$D -o $D/$p $D/$p.cpp $(rxlib plain -O2) -pthread
      done
      $D/cw_test ;;
    sonde)
      D=$(stage sonde dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sonde/rs41_tx.h $T/sonde/rs41_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/rs41_test.cpp $(rxlib plain -O2) -pthread
      $D/t ;;
    sonde_types)
      D=$(stage sonde_types dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sonde/sonde_tx.h $T/sonde/rs41_tx.h $T/sonde/dfm_tx.h $T/sonde/m10_tx.h $T/sonde/m20_tx.h $T/sonde/types_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/types_test.cpp $(rxlib plain -O2) -pthread
      $D/t ;;
    sonde_dfm|sonde_m10|sonde_m20)
      n=${t#sonde_}
      D=$(stage $t dsp.h dsp.cpp common.h sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp)
      cp $T/sonde/sonde_tx.h $T/sonde/${n}_tx.h $T/sonde/${n}_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/${n}_test.cpp $D/dsp.cpp $D/sonde_fsk.cpp $D/dfm.cpp $D/m10.cpp $D/m20.cpp
      $D/t ;;
    vdl2)
      D=$(stage vdl2 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/vdl2/vdl2_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/vdl2_test.cpp $(rxlib plain -O2) -pthread
      $D/t ;;
    tetra)
      D=$(stage tetra dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp tetra.h tetra.cpp)
      cp $T/dsp/audio_out.h $T/tetra/tetra_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/tetra_test.cpp $(rxlib plain -O2) -pthread
      $D/t
      # the automatic voice choice, with TETRA main carrier and Direct Mode recognition
      D=$(stage voiceauto dsp.h dsp.cpp analog_rx.h pager_multi.h spur_filter.h cw.h dfm.h m10.h m20.h sonde_fsk.h dstar.h ysf.h m17.h tetra.h tetrapol.h p25.h p25_voice.h p25p2_voice.h tetra_dmo.h tetra_speech.h tetra_voice.h voice_auto.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h rs41.h vdl2.h dmr.h dpmr.h nxdn.h rds.h common.h fifo_writer.h)
      cp $T/dsp/audio_out.h $T/dstar/dv_signal.h $T/dstar/dstar_tx.h $T/ysf/ysf_tx.h $T/m17/m17_tx.h $T/tetrapol/netid_signals.h $T/tetrapol/tetrapol_tx.h $T/p25/p25_tx.h $T/p25voice/p25_ldus.h $T/p25p2/p25p2_tx.h $T/nxdn/nxdn_tx.h $T/voiceauto/tetra_dmo_tx.h $T/tetravoice/tetra_voice_tx.h $T/voiceauto/voiceauto_test.cpp $D/
      openacelp $D
      g++ -O2 -std=c++17 -DNETID_P25 -I$D -I$ROOT/third_party/openacelp/include -o $D/t $D/voiceauto_test.cpp $(rxlib plain -O2) $D/oa_*.o -pthread
      S=$(samples dmr)
      $D/t $S/dmr_repeater.f32 $S/dmr_late_entry.f32 ;;
    tetrapol)
      D=$(stage tetrapol dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h dstar.h dstar.cpp ysf.h ysf.cpp m17.h m17.cpp tetra.h tetra.cpp tetrapol.h tetrapol.cpp p25.h p25.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dstar/dv_signal.h $T/dstar/dstar_tx.h $T/ysf/ysf_tx.h $T/m17/m17_tx.h $T/tetrapol/netid_signals.h $T/tetrapol/tetrapol_tx.h $T/tetrapol/tetrapol_test.cpp $T/p25/p25_tx.h $T/dmr/dmr_test.cpp $D/
      g++ $ASAN -std=c++17 -DNETID_P25 -I$D -o $D/t $D/tetrapol_test.cpp $(rxlib asan $ASAN) -pthread
      S=$(samples dmr)
      $D/t $S/dmr_repeater.f32 $S/dmr_weak_100ppm.f32 ;;
    p25)
      D=$(stage p25 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h dstar.h dstar.cpp ysf.h ysf.cpp m17.h m17.cpp tetra.h tetra.cpp tetrapol.h tetrapol.cpp p25.h p25.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dstar/dv_signal.h $T/dstar/dstar_tx.h $T/ysf/ysf_tx.h $T/m17/m17_tx.h $T/tetrapol/netid_signals.h $T/tetrapol/tetrapol_tx.h $T/p25/p25_tx.h $T/p25/p25_test.cpp $T/dmr/dmr_test.cpp $D/
      g++ $ASAN -std=c++17 -I$D -o $D/t $D/p25_test.cpp $(rxlib asan $ASAN) -pthread
      S=$(samples dmr)
      $D/t $S/dmr_repeater.f32 $S/dmr_weak_100ppm.f32 ;;
    tetravoice)
      D=$H/tetravoice; mkdir -p $D
      openacelp $D
      g++ -O2 -std=c++17 -I$APP -I$ROOT/third_party/openacelp/include -o $D/t $T/tetravoice/tetravoice_test.cpp $(rxlib plain -O2) $D/oa_*.o -pthread
      $D/t ;;
    p25voice)
      D=$H/p25voice; mkdir -p $D
      for f in ecc mbelib imbe7200x4400 ambe3600x2400 ambe3600x2450; do gcc -w -O2 -I$ROOT/third_party/mbelib -c $ROOT/third_party/mbelib/$f.c -o $D/$f.o; done
      g++ $ASAN -std=c++17 -I$APP -I$ROOT/third_party/mbelib -o $D/t $T/p25voice/p25voice_test.cpp $(rxlib asan $ASAN) $D/*.o -pthread
      $D/t ;;
    p25p2)
      D=$H/p25p2; mkdir -p $D
      for f in ecc mbelib imbe7200x4400 ambe3600x2400 ambe3600x2450; do gcc -w -O2 -I$ROOT/third_party/mbelib -c $ROOT/third_party/mbelib/$f.c -o $D/$f.o; done
      g++ $ASAN -std=c++17 -I$APP -I$ROOT/third_party/mbelib -o $D/t $T/p25p2/p25p2_test.cpp $(rxlib asan $ASAN) $D/*.o -pthread
      $D/t ;;
    mpt1327)
      D=$(stage mpt1327 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp mpt1327.h mpt1327.cpp)
      cp $T/dsp/audio_out.h $T/dstar/dv_signal.h $T/mpt1327/mpt1327_tx.h $T/mpt1327/mpt1327_test.cpp $T/mpt1327/mpt1327_file.cpp $D/
      g++ $ASAN -std=c++17 -I$D -o $D/t $D/mpt1327_test.cpp $(rxlib asan $ASAN) -pthread
      g++ -O2 -std=c++17 -I$D -o $D/mpt1327_file $D/mpt1327_file.cpp $(rxlib plain -O2) -pthread
      $D/t ;;
    hdlc4800)
      D=$(stage hdlc4800 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h dstar.h dstar.cpp ysf.h ysf.cpp m17.h m17.cpp tetra.h tetra.cpp tetrapol.h tetrapol.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp packet.h packet.cpp packet_fec.h packet_fec.cpp hdlc4800.h hdlc4800.cpp)
      cp $T/dsp/audio_out.h $T/dstar/dv_signal.h $T/dstar/dstar_tx.h $T/ysf/ysf_tx.h $T/m17/m17_tx.h $T/tetrapol/netid_signals.h $T/tetrapol/tetrapol_tx.h $T/p25/p25_tx.h $T/mpt1327/mpt1327_tx.h $T/packet/packet_tx.h $T/hdlc4800/hdlc4800_tx.h $T/hdlc4800/hdlc4800_test.cpp $T/hdlc4800/hdlc4800_file.cpp $T/dmr/dmr_test.cpp $D/
      g++ $ASAN -std=c++17 -I$D -o $D/t $D/hdlc4800_test.cpp $(rxlib asan $ASAN) -pthread
      g++ -O2 -std=c++17 -I$D -o $D/hdlc4800_file $D/hdlc4800_file.cpp $(rxlib plain -O2) -pthread
      S=$(samples dmr)
      $D/t $S/dmr_repeater.f32 $S/dmr_weak_100ppm.f32 ;;
    wmbus)
      D=$(stage wmbus dsp.h dsp.cpp wmbus.h wmbus.cpp common.h)
      cp $T/wmbus/wmbus_tx.h $T/wmbus/wmbus_test.cpp $T/wmbus/wmbus_file.cpp $T/packet/packet_tx.h $T/mpt1327/mpt1327_tx.h $D/
      g++ $ASAN -std=c++17 -I$D -o $D/t $D/wmbus_test.cpp $D/wmbus.cpp $D/dsp.cpp -pthread
      g++ -O2 -std=c++17 -I$D -o $D/wmbus_file $D/wmbus_file.cpp $D/wmbus.cpp $D/dsp.cpp -pthread
      $D/t ;;
    iridium)
      D=$(stage iridium dsp.h dsp.cpp iridium.h iridium.cpp common.h)
      cp $T/iridium/iridium_tx.h $T/iridium/iridium_test.cpp $T/iridium/iridium_file.cpp $D/
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      # the tables with the plain build; every part once more, short ("quick"), with the sanitizers,
      # which take about five times as long here
      g++ -O2 -std=c++17 -I$D -I$ROOT/third_party/welle.io/src -o $D/t $D/iridium_test.cpp $D/iridium.cpp $D/dsp.cpp $KF/kiss_fft.c -pthread
      g++ $ASAN -std=c++17 -I$D -I$ROOT/third_party/welle.io/src -o $D/ta $D/iridium_test.cpp $D/iridium.cpp $D/dsp.cpp $KF/kiss_fft.c -pthread
      g++ -O2 -std=c++17 -I$D -I$ROOT/third_party/welle.io/src -o $D/iridium_file $D/iridium_file.cpp $D/iridium.cpp $D/dsp.cpp $KF/kiss_fft.c -pthread
      $D/t
      echo "mit AddressSanitizer und UndefinedBehaviorSanitizer (kurz):"; $D/ta quick ;;
    lora)
      D=$(stage lora dsp.h dsp.cpp lora.h lora.cpp common.h)
      cp $T/lora/lora_tx.h $T/lora/lora_test.cpp $T/lora/lora_file.cpp $D/
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      # as with iridium: the tables with the plain build, then every part once more, short, with the sanitizers
      g++ -O2 -std=c++17 -I$D -I$ROOT/third_party/welle.io/src -o $D/t $D/lora_test.cpp $D/lora.cpp $D/dsp.cpp $KF/kiss_fft.c -pthread
      g++ $ASAN -std=c++17 -I$D -I$ROOT/third_party/welle.io/src -o $D/ta $D/lora_test.cpp $D/lora.cpp $D/dsp.cpp $KF/kiss_fft.c -pthread
      g++ -O2 -std=c++17 -I$D -I$ROOT/third_party/welle.io/src -o $D/lora_file $D/lora_file.cpp $D/lora.cpp $D/dsp.cpp $KF/kiss_fft.c -pthread
      $D/t
      echo "mit AddressSanitizer und UndefinedBehaviorSanitizer (kurz):"; $D/ta quick ;;
    dmr)
      D=$(stage dmr dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dmr/dmr_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/dmr_test.cpp $(rxlib plain -O2) -pthread
      $D/t
      # sample positions across 2^31 and 2^32 with every `long` of the decoder made 32 bits, as on
      # armeabi-v7a, under AddressSanitizer and UndefinedBehaviorSanitizer. This models only the word
      # `long` written in the decoder; it is still a 64-bit build and cannot see a library call that
      # takes `long` given a 64-bit value. labs() is ruled out by the check below; for lround(),
      # lrint() and the like only reading the code helps (the decoders use llround() on positions).
      if grep -nE '\b(std::)?labs\(' $APP/dmr.cpp $APP/dpmr.cpp; then echo "   FAIL labs() on a 64-bit value: 32 bits on armeabi-v7a, use llabs()"; exit 1; fi
      for f in dmr.h dmr.cpp voice_out.h; do perl -pe 's/long long/LL_KEEP/g; s/\blong\b/int32_t/g; s/LL_KEEP/long long/g' $APP/$f > $D/$f; done
      g++ -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -std=c++17 -I$D -o $D/t32 $D/dmr_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/pager_multi.cpp $D/spur_filter.cpp $D/cw.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/sonde_fsk.cpp $D/dfm.cpp $D/m10.cpp $D/m20.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/nxdn.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t32 --wrap ;;
    mbelib)
      D=$H/mbelib; mkdir -p $D
      for f in ecc mbelib ambe3600x2400 ambe3600x2450 imbe7200x4400 imbe7100x4400; do
        gcc -w -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -I$ROOT/third_party/mbelib -c $ROOT/third_party/mbelib/$f.c -o $D/$f.o
      done
      g++ -std=c++17 -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -I$ROOT/third_party/mbelib -o $D/t $T/mbelib/mbelib_test.cpp $D/*.o -lm
      $D/t ;;
    dpmr)
      D=$(stage dpmr dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dpmr/dpmr_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/dpmr_test.cpp $(rxlib plain -O2) -pthread
      $D/t
      # sample positions across 2^31 and 2^32 with every `long` of the decoder made 32 bits, as on
      # armeabi-v7a, under AddressSanitizer and UndefinedBehaviorSanitizer (only the word `long`, see dmr)
      for f in dpmr.h dpmr.cpp nxdn.h nxdn.cpp; do perl -pe 's/long long/LL_KEEP/g; s/\blong\b/int32_t/g; s/LL_KEEP/long long/g' $APP/$f > $D/$f; done
      g++ -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -std=c++17 -I$D -o $D/t32 $D/dpmr_test.cpp $D/dsp.cpp $D/analog_rx.cpp $D/pager_multi.cpp $D/spur_filter.cpp $D/cw.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/sonde_fsk.cpp $D/dfm.cpp $D/m10.cpp $D/m20.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/nxdn.cpp $D/rds.cpp $D/fifo_writer.cpp -pthread
      $D/t32 --wrap ;;
    nxdn)
      D=$(stage nxdn dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/nxdn/nxdn_test.cpp $T/nxdn/nxdn_tx.h $T/dmr/dmr_test.cpp $T/dpmr/dpmr_test.cpp $D/
      # mbelib for the vocoder test frames of TS 1-A 7.2.1 and 7.2.2
      for f in ecc mbelib ambe3600x2400 ambe3600x2450 imbe7200x4400 imbe7100x4400; do gcc -w -O2 -I$ROOT/third_party/mbelib -c $ROOT/third_party/mbelib/$f.c -o $D/mbe_$f.o; done
      g++ -O2 -std=c++17 -I$D -I$ROOT/third_party/mbelib -o $D/t $D/nxdn_test.cpp $(rxlib plain -O2) $D/mbe_*.o -pthread -lm
      # the DMR and dPMR test transmitters' recordings: signals that must not start NXDN
      S=$(samples dmr); S2=$(samples dpmr)
      $D/t $S/dmr_repeater.f32 $S/dmr_weak_100ppm.f32 $S2/dpmr_call.f32
      # the long-running case once more under AddressSanitizer and UndefinedBehaviorSanitizer (sample
      # positions are int64_t: there is no `long` to make 32 bits as for dmr and dpmr)
      if grep -nE '\b(std::)?labs\(|\blong\b' $APP/nxdn.cpp $APP/nxdn.h | grep -v 'long long'; then echo "   FAIL labs() or long in the NXDN decoder: 32 bits on armeabi-v7a"; exit 1; fi
      g++ -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -std=c++17 -I$D -I$ROOT/third_party/mbelib -o $D/t32 $D/nxdn_test.cpp $(rxlib asan1 -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined) $D/mbe_*.o -pthread -lm
      $D/t32 --wrap ;;
    dstar|ysf)
      # the decoders sit behind AnalogRx's signalling sink, so only these two tests stage them; the DMR
      # test transmitter is built here once more: its recordings are the DMR signals that must not start them
      D=$(stage $t dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h dstar.h dstar.cpp ysf.h ysf.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dstar/dv_signal.h $T/dstar/dstar_tx.h $T/ysf/ysf_tx.h $T/dstar/dstar_test.cpp $T/ysf/ysf_test.cpp $T/dstar/dv_file.cpp $T/dmr/dmr_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/${t}_test.cpp $(rxlib plain -O2) -pthread
      g++ -O2 -std=c++17 -I$D -o $D/dv_file $D/dv_file.cpp $(rxlib plain -O2) -pthread
      S=$(samples dmr)
      $D/t $S/dmr_repeater.wav $S/dmr_alias_gps.f32 $S/dmr_weak_100ppm.f32 ;;
    m17)
      D=$(stage m17 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp m17.h m17.cpp m17_voice.h m17_voice.cpp)
      cp $T/dsp/audio_out.h $T/m17/m17_test.cpp $T/m17/m17_tx.h $D/
      bash $ROOT/scripts/codec2_generated.sh --check | sed 's/^/   /'
      # codec2 as the app builds it (CMakeLists.txt): the codec core, encoder included for the test transmitter
      C2=$ROOT/third_party/codec2; C2DEF="-DCODEC2_MODE_EN_DEFAULT=0 -DCODEC2_MODE_3200_EN=1 -DCODEC2_MODE_1600_EN=1"
      for f in src/codec2 src/codec2_fft src/interp src/lpc src/lsp src/mbest src/newamp1 src/nlp src/pack src/phase src/postfilter src/quantise src/sine src/kiss_fft src/kiss_fftr generated/codebook generated/codebookd generated/codebookjmv generated/codebookge generated/codebooknewamp1 generated/codebooknewamp1_energy; do
        gcc -O2 -w $C2DEF -I$C2/src -I$C2/generated -c $C2/$f.c -o $D/c2_$(basename $f).o
      done
      g++ -O2 -std=c++17 $C2DEF -I$D -I$C2/src -I$C2/generated -o $D/t $D/m17_test.cpp $D/m17_voice.cpp $(rxlib plain -O2) $D/c2_*.o -pthread -lm
      $D/t ;;
    rds)
      D=$(stage rds dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/rds/rds_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/rds_test.cpp $(rxlib plain -O2) -pthread
      for c in "0.01 8 0" "0.3 8 3000" "0.6 10 -2000"; do set -- $c; echo -n "   Rauschen $1, Ablage $3 Hz: "; $D/t $1 $2 $3 | tr '\n' ' '; echo; done
      # realistic: RDS at 2 kHz deviation, loud compressed music, 5 us multipath echo at -8 dB
      for c in "0.01 8 0 0.027 1" "0.2 8 0 0.027 1"; do set -- $c; echo -n "   Musik + Mehrweg, RDS 2 kHz, Rauschen $1: "; $D/t $@ | tr '\n' ' '; echo; done
      # sample gap at 3 s (retune of the stick, USB hiccup): back within a second
      for g in 777 5000; do echo -n "   Lücke $g Samples: "; $D/t 0.01 5 0 0.045 0 $g | tr '\n' ' '; echo; done
      # dynamic PS (name changes in the middle of a cycle, like SRF 1): never a mix of two names
      for c in "0.01 24 0" "0.3 24 0"; do set -- $c; echo -n "   Wechselnder Sendername, Rauschen $1: "; $D/t $1 $2 $3 0.045 0 0 1 | tr '\n' ' '; echo; done ;;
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
      D=$(stage engine dvb_fec.h dvb_fec.cpp dvbt_rx.h dvbt_rx.cpp dvbt2_tables.h dvbt2_fft.h dvbt2_frame.h dvbt2_frame.cpp dvbt2_sync.h dvbt2_sync.cpp dvbt2_demod.h dvbt2_demod.cpp dvbt2_rx.h dvbt2_rx.cpp dvbs_demod.h dvbs_demod.cpp dvbs_rx.h dvbs_rx.cpp ts_demux.h ts_demux.cpp ts_decode.h ts_decode.cpp ts_player.h ts_player.cpp engine.h engine.cpp hackrf_sdr.h hackrf_sdr.cpp hackrf_util.h dect.h dect.cpp cvbs.h cvbs.cpp atv_rx.h atv_rx.cpp tuner_filter.h spur_cal.h spur_cal.cpp sdr_device.h sdr_device.cpp recorder.h recorder.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp ais_rx.h ais_rx.cpp acars_rx.h acars_rx.cpp wmbus.h wmbus.cpp iridium.h iridium.cpp lora.h lora.cpp dsp.h dsp.cpp spectrum.h spectrum.cpp search_spectrum.h search_spectrum.cpp fifo_writer.h fifo_writer.cpp common.h)
      cp $T/engine/*.h $T/engine/*.cpp $T/wmbus/wmbus_tx.h $T/hackrf/fake_hackrf.h $T/hackrf/fake_hackrf.cpp $D/
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      HRF=$ROOT/third_party/hackrf/libhackrf/src
      # the HackRF on its own first (filter, signals through HackRfSdr, receive only), then in the engine
      g++ -O2 -std=c++17 -I$D -I$HRF -o $D/hackrf_test $T/hackrf/hackrf_test.cpp $D/hackrf_sdr.cpp $D/fake_hackrf.cpp -pthread
      $D/hackrf_test $ROOT 2>&1 | grep -v "^PocketSpectra"
      # the DECT band occupancy (energy only) on its own, then in the engine with the HackRF
      g++ -O2 -std=c++17 -I$D -I$HRF -o $D/dect_test $T/dect/dect_test.cpp $D/dect.cpp $D/hackrf_sdr.cpp $D/fake_hackrf.cpp -pthread
      $D/dect_test $ROOT 2>&1 | grep -v "^PocketSpectra"
      g++ -O2 -std=c++17 -I$D -I$HRF -I$ROOT/third_party/welle.io/src -I$KF $TS_INC -o $D/t $D/main.cpp $D/engine.cpp $D/hackrf_sdr.cpp $D/dect.cpp $D/cvbs.cpp $D/atv_rx.cpp $D/fake_hackrf.cpp $D/spur_cal.cpp $D/sdr_device.cpp $D/recorder.cpp $D/analog_rx.cpp $D/pager_multi.cpp $D/spur_filter.cpp $D/cw.cpp $D/noise_reduction.cpp $D/rs41.cpp $D/sonde_fsk.cpp $D/dfm.cpp $D/m10.cpp $D/m20.cpp $D/vdl2.cpp $D/dmr.cpp $D/dpmr.cpp $D/nxdn.cpp $D/rds.cpp $D/ais_rx.cpp $D/acars_rx.cpp $D/wmbus.cpp $D/iridium.cpp $D/lora.cpp $D/dvb_fec.cpp $D/dvbs_demod.cpp $D/dvbs_rx.cpp $D/dvbt_rx.cpp $D/dvbt2_frame.cpp $D/dvbt2_sync.cpp $D/dvbt2_demod.cpp $D/dvbt2_rx.cpp $D/ts_demux.cpp $D/ts_decode.cpp $D/ts_player.cpp $D/dsp.cpp $D/spectrum.cpp $D/search_spectrum.cpp $D/fifo_writer.cpp $D/fake_rtlsdr.cpp $KF/kiss_fft.c $(ts_libs) -pthread
      $D/t $D/fifo 2>&1 | grep -v "^PocketSpectra"
      # the real audio_out.cpp (the engine test above has a stub) against a scripted AAudio:
      # reopening after a stream error
      D=$(stage audioout audio_out.h audio_out.cpp recorder.h recorder.cpp common.h)
      mkdir -p $D/aaudio; cp $ROOT/desktop/native/shim/aaudio/AAudio.h $D/aaudio/; cp $T/audioout/audio_out_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/t $D/audio_out_test.cpp $D/audio_out.cpp $D/recorder.cpp -pthread
      $D/t 2>&1 | grep -v "^PocketSpectra" ;;
    dab)
      D=$(stage dab dab_rx.h dab_rx.cpp common.h)
      cp $T/dab/audio_out.h $T/dab/main.cpp $D/
      cmake -S $T/dab -B $D/b -G Ninja -DSTAGE=$D >/dev/null && cmake --build $D/b >/dev/null
      $D/b/dabtest $T/data/dab_melbourne_9A_2048k.cu8 2>/dev/null | grep -E "^t=|^audio|^slides" ;
      $D/b/dabtest $T/data/dab_melbourne_9A_2048k.cu8 2>/dev/null | grep STATE | python3 -I -c "
import sys,json; s=json.loads(sys.stdin.read()[6:]); print('ensemble:',s['ensemble'],'| services:',len(s['services']),'| sync:',s['sync'],'| snr: %.1f'%s['snr'],'| mode:',s['mode'],'| Frequenzkorrektur:',s['corr'],'Hz')
ok=s['ensemble'].strip()=='DAB Melbourne 1' and len(s['services'])>=20 and s['sync']==1 and 'HE-AAC' in s['mode']
print('   OK   Ensemble, 20+ Sender, Sync, HE-AAC-Ton' if ok else '   FAIL DAB: Ensemble, Sender, Sync oder Tonformat falsch'); sys.exit(0 if ok else 1)"
      # exactly 6.08 s of stereo: a decoder that takes the HE-AAC v2 stream for mono (as FAAD2 2.11.4
      # reports it) doubles every sample: 11.92 s instead of 6.08 s
      $D/b/dabtest $T/data/dab_melbourne_9A_2048k.cu8 2>/dev/null | python3 -I -c "
import sys,re; t=sys.stdin.read(); m=re.search(r'audio frames=(\d+).*rms=(\d+)', t)
ok=m and int(m.group(1))==291840 and int(m.group(2))>100
print('   OK   Ton dekodiert (%s Abtastwerte, RMS %s)'%(m.group(1),m.group(2)) if ok else '   FAIL DAB: Ton fehlt oder nicht 291840 Abtastwerte (%s)'%(m.group(1) if m else 'keine')); sys.exit(0 if ok else 1)"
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
      $H/rtl_433/src/rtl_433 -r cu8:$D/fifo -s 250k -F json -M level -C si -Y autolevel 2>/dev/null > $D/out.json &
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
print('   OK   beide Sensoren mit Kennung und Temperatur' if not miss else '   FAIL fehlt: %s'%miss); sys.exit(1 if miss else 0)" $D/out.json
      # weak sensor at the noise floor the app's gain control holds (about -31 dBFS): 18 dB weaker,
      # after 3 s of noise; the fixed detection level of rtl_433 (-12 dB) would miss it
      python3 -I -c "
import random,sys
random.seed(1); d=open(sys.argv[1],'rb').read()
q=lambda v: max(0,min(255,int(round(v))))
noise=bytes(q(127.5+random.gauss(0,2.5)) for _ in range(2*750000))
weak=bytes(q((b-127.5)*0.12+127.5+random.gauss(0,2.5)) for b in d)
open(sys.argv[2],'wb').write(noise+weak+noise)" $T/data/nexus_433.92M_250k.cu8 $D/weak.cu8
      n=$($H/rtl_433/src/rtl_433 -r cu8:$D/weak.cu8 -s 250k -F json -Y autolevel 2>/dev/null | grep -c Nexus-TH)
      if [ "$n" -ge 1 ]; then echo "   OK   schwacher Sensor (-18 dB, Rauschen -31 dBFS): $n Telegramme"; else echo "   FAIL schwacher Sensor nicht dekodiert"; false; fi ;;
    adsb)
      host_tools
      D=$H/adsb; mkdir -p $D/json; rm -rf $D/json/* $D/fifo; mkfifo $D/fifo
      $H/dump1090/dump1090 --ifile $D/fifo --iformat UC8 --write-json $D/json --write-json-every 1 --quiet --lat 37.5 --lon 15.0 >/dev/null 2>&1 &
      sleep 0.3; python3 -I $T/adsb_pace.py $T/data/adsb_modes1_2400k.cu8 $D/fifo 4800000 &
      # reads the list as soon as it has the aircraft with its position, for up to 30 s (not after a
      # fixed pause: a slow runner had nothing yet, a fast one waited for nothing)
      python3 -I -c "
import json,sys,time
t0=time.time(); a={'aircraft':[]}; ok=False
while not ok and time.time()-t0<30:
  try: a=json.load(open(sys.argv[1]))
  except (OSError,ValueError): pass
  ok=any(x.get('hex')=='4d2023' and (x.get('flight') or '').strip()=='AMC421' and abs(x.get('lat',0)-36.956)<0.01 and abs(x.get('lon',0)-13.858)<0.01 for x in a['aircraft'])
  if not ok: time.sleep(0.2)
for x in a['aircraft']: print('  ',{k:x.get(k) for k in ('hex','flight','alt_baro','gs','track','lat','lon')})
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
      $H/multimon/multimon-ng -q -t raw -A $D/a0.15.raw 2>/dev/null | sed 's/^/     /'
      # the same packets on an NFM carrier (3 kHz deviation, 12.5 kHz filter) through AnalogRx's
      # discriminator tap as the app feeds multimon-ng, at the full input and at the narrow one of
      # "Fokus" (240 kS/s), with noise in the channel (levels kept inside the converter, see
      # radio_tap.cpp): at the narrow one at least as many (one less at most)
      D=$(stage aprs dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $(rxlib plain -O2) -pthread
      ALL=(); for i in 1 2 3 4; do ALL+=("${PKTS[@]}"); done
      python3 -I $T/aprs/gen_afsk.py $D/rf.raw 0 "${ALL[@]}"
      # 22050 Hz s16 -> 48 kHz float32 at 0.8 of full scale (radio_tap's full deviation)
      python3 -I -c 'import sys, numpy as np; a = np.fromfile(sys.argv[1], "<i2") / 32767 * 1.6; t = np.arange(int(len(a) * 48000 / 22050)) * 22050 / 48000; np.interp(t, np.arange(len(a)), a).astype("<f4").tofile(sys.argv[2])' $D/rf.raw $D/rf.f32
      echo "   NFM durch AnalogRx (Pakete von ${#ALL[@]}): S/N in 48 kHz  1,92 MS/s  240 kS/s"
      for snr in 10 5 4 3 2 1; do
        for r in full narrow; do
          : > $D/pcm-$r.raw
          $D/tap $D/rf.f32 $D/out.f32 fm $snr 12500 $r-agc $D/pcm-$r.raw 2>/dev/null
          eval N_$r=$($H/multimon/multimon-ng -q -t raw -A $D/pcm-$r.raw 2>/dev/null | grep -c "^APRS: " || true)
        done
        echo "     $snr dB  $N_full  $N_narrow"
        if [ $snr -ge 10 ] && { [ "$N_full" != "${#ALL[@]}" ] || [ "$N_narrow" != "${#ALL[@]}" ]; }; then echo "   APRS FAIL: nicht alle Pakete bei $snr dB"; exit 1; fi
        [ "$N_narrow" -ge $((N_full - 1)) ] || { echo "   APRS FAIL: 240 kS/s schlechter als 1,92 MS/s bei $snr dB"; exit 1; }
      done ;;
    atv)
      D=$(stage atv common.h cvbs.h cvbs.cpp atv_rx.h atv_rx.cpp)
      cp $T/atv/atv_tx.h $T/atv/atv_test.cpp $D/
      echo '#include "common.h"' > $D/lut.cpp; echo 'const U8Lut kU8;' >> $D/lut.cpp
      # the options of the app's build
      g++ -O3 -ffast-math -fno-finite-math-only -std=c++17 -I$D -c -o $D/cvbs.o $D/cvbs.cpp
      g++ -O3 -ffast-math -fno-finite-math-only -std=c++17 -I$D -c -o $D/atv_rx.o $D/atv_rx.cpp
      g++ -O2 -std=c++17 -I$D -o $D/atv_test $D/atv_test.cpp $D/lut.cpp $D/cvbs.o $D/atv_rx.o -pthread
      $D/atv_test fm & a=$!
      $D/atv_test am
      wait $a
      $D/atv_test rtl
      $D/atv_test noise ;;
    ts)
      D=$(stage ts common.h ts_demux.h ts_demux.cpp ts_decode.h ts_decode.cpp ts_player.h ts_player.cpp)
      g++ -O2 -std=c++17 -I$D $TS_INC -o $D/ts_test $T/ts/ts_test.cpp $D/ts_demux.cpp $D/ts_decode.cpp $D/ts_player.cpp $(ts_libs) -pthread
      $D/ts_test $T/ts/streams ;;
    dvbs)
      D=$(stage dvbs common.h dvb_fec.h dvb_fec.cpp dvbs_demod.h dvbs_demod.cpp dvbs_rx.h dvbs_rx.cpp)
      cp $T/dvbs/dvbs_tx.h $T/dvbs/dvbs_test.cpp $D/
      echo '#include "common.h"' > $D/lut.cpp; echo 'const U8Lut kU8;' >> $D/lut.cpp
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      # the options of the app's build
      for f in dvb_fec dvbs_demod dvbs_rx; do g++ -O3 -ffast-math -fno-finite-math-only -std=c++17 -I$D -I$KF $TS_INC -c -o $D/$f.o $D/$f.cpp; done
      gcc -O3 -ffast-math -w -c -o $D/kiss_fft.o $KF/kiss_fft.c
      g++ -O2 -std=c++17 -I$D -I$KF $TS_INC -o $D/dvbs_test $D/dvbs_test.cpp $D/lut.cpp $D/dvb_fec.o $D/dvbs_demod.o $D/dvbs_rx.o $D/kiss_fft.o -pthread
      $D/dvbs_test fec
      $D/dvbs_test vectors $T/dvbs/vectors
      $D/dvbs_test rx & a=$!
      $D/dvbs_test noise
      wait $a
      $D/dvbs_test table ;;
    dvbt)
      D=$(stage dvbt common.h dvb_fec.h dvb_fec.cpp dvbt_rx.h dvbt_rx.cpp)
      cp $T/dvbt/dvbt_tx.h $T/dvbt/dvbt_test.cpp $D/
      echo '#include "common.h"' > $D/lut.cpp; echo 'const U8Lut kU8;' >> $D/lut.cpp
      KF=$ROOT/third_party/welle.io/src/libs/kiss_fft
      INC="-I$D -I$KF -I$ROOT/third_party/welle.io/src -I$ROOT/third_party/xdsopl-ldpc"
      gcc -O3 -ffast-math -I$KF -c -o $D/kiss.o $KF/kiss_fft.c
      for f in dvb_fec dvbt_rx; do g++ -O3 -ffast-math -fno-finite-math-only -std=c++17 $INC -c -o $D/$f.o $D/$f.cpp & done; wait
      g++ -O2 -std=c++20 $INC -o $D/t $D/dvbt_test.cpp $D/lut.cpp $D/dvb_fec.o $D/dvbt_rx.o $D/kiss.o -pthread
      g++ $ASAN -std=c++20 $INC -o $D/ta $D/dvbt_test.cpp $D/lut.cpp $D/dvb_fec.cpp $D/dvbt_rx.cpp $D/kiss.o -pthread
      # independent parts, three at a time
      printf '%s\n' "noise 0 2" "noise 2 4" "noise 4 5" "noise 5 6" "noise 6 7" modes channel change false | xargs -P 3 -I{} sh -c "$D/t {}"
      echo "mit AddressSanitizer und UndefinedBehaviorSanitizer (kurz):"; $D/ta quick ;;
    dvbt2)
      D=$(stage dvbt2 common.h dvb_fec.h dvb_fec.cpp dvbt2_tables.h dvbt2_fft.h dvbt2_frame.h dvbt2_frame.cpp dvbt2_sync.h dvbt2_sync.cpp dvbt2_demod.h dvbt2_demod.cpp dvbt2_rx.h dvbt2_rx.cpp)
      cp $T/dvbt2/dvbt2_tx.h $T/dvbt2/dvbt2_test.cpp $D/
      INC="-I$D -I$ROOT/third_party/xdsopl-ldpc"
      for f in dvb_fec dvbt2_frame dvbt2_sync dvbt2_demod dvbt2_rx; do g++ -O3 -ffast-math -fno-finite-math-only -std=c++17 $INC -c -o $D/$f.o $D/$f.cpp & done; wait
      echo '#include "common.h"' > $D/lut.cpp; echo 'const U8Lut kU8;' >> $D/lut.cpp
      g++ -O2 -std=c++17 $INC -o $D/t $D/dvbt2_test.cpp $D/lut.cpp $D/*.o -pthread
      $D/t vectors $T/dvbt2/vectors
      printf '%s\n' tables "shapes 3" special lite offsets echoes nothing threads | xargs -P 3 -I{} sh -c "$D/t {}" ;;
    packet)
      host_tools
      # the decoder is fed through AnalogRx's discriminator sink, so only this test stages it
      D=$(stage packet dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h packet.h packet.cpp packet_fec.h packet_fec.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/packet/packet_tx.h $T/packet/packet_fec_tx.h $T/packet/packet_test.cpp $T/packet/packet_fec_test.cpp $T/packet/packet_file.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/packet_test $D/packet_test.cpp $(rxlib plain -O2) -pthread
      g++ -O2 -std=c++17 -I$D -o $D/packet_file $D/packet_file.cpp $D/packet.cpp $D/packet_fec.cpp
      # the test transmitter against an independent decoder: multimon-ng must read all five frames
      $D/packet_test bits $D/bits.raw
      $H/multimon/multimon-ng -q -t raw -a FSK9600 $D/bits.raw > $D/multimon.txt 2>/dev/null
      N=$(grep -c "^FSK9600: fm " $D/multimon.txt || true)
      echo "   Testsender gegen multimon-ng FSK9600: $N von 5 Rahmen"
      [ "$N" = 5 ] && grep -q "fm N0CALL-9 to APRS-0 via DB0XYZ-0,WIDE2-1 UI" $D/multimon.txt && grep -q "fm DB0XYZ-7 to N0CALL-0 I22" $D/multimon.txt || { echo "   PACKET FAIL"; exit 1; }
      $D/packet_test
      g++ -O2 -std=c++17 -I$D -o $D/packet_fec_test $D/packet_fec_test.cpp $(rxlib plain -O2) -pthread
      $D/packet_fec_test ;;
    bpsk)
      # BPSK telemetry of satellites: a received packet of AO-73, then the own transmitter over AnalogRx
      D=$(stage bpsk dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h packet.h packet.cpp packet_fec.h packet_fec.cpp bpsk.h bpsk.cpp wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/packet/packet_tx.h $T/bpsk/bpsk_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/bpsk_test $D/bpsk_test.cpp $(rxlib plain -O2) -pthread
      $D/bpsk_test $T/bpsk/ao73.txt ;;
    sstv)
      # PySSTV test card over FM (ISS) and USB (shortwave) -> AnalogRx audio tap -> Robot36 decoder
      D=$(stage sstv dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $(rxlib plain -O2) -pthread
      python3 -I $T/sstv/gen_sstv.py $D
      mkdir -p $D/java/stub/android/graphics $D/java/out
      cp $T/sstv/stubs/*.java $D/java/stub/android/graphics/
      javac -nowarn -d $D/java/out $D/java/stub/android/graphics/*.java $ROOT/app/src/main/java/xdsopl/robot36/*.java $T/sstv/SstvTest.java $T/sstv/SstvPartTest.java
      # Robot36 through the receiver's full input (1.92 MS/s, as the app runs SSTV); the other modes
      # test the decoder behind it and take the reduced input (240 kS/s): an eighth of the samples
      for m in robot36 martin1 pd120 scottie1; do
        for mod in fm usb; do
          $D/tap $D/$m.f32 $D/$m-$mod.f32 $mod 25 0 $([ $m = robot36 ] || echo narrow)
          r=$(java -cp $D/java/out SstvTest $D/$m-$mod.f32 $D/$m-$mod.ppm)
          report "$m über $mod: $r · " python3 -I $T/sstv/compare.py $D/${m}_ref.png $D/$m-$mod.ppm
        done
      done
      # Robot36 once more at the reduced input, the input of "Fokus": the same picture as at the full one
      for mod in fm usb; do
        $D/tap $D/robot36.f32 $D/robot36-$mod-n.f32 $mod 25 0 narrow
        r=$(java -cp $D/java/out SstvTest $D/robot36-$mod-n.f32 $D/robot36-$mod-n.ppm)
        report "robot36 über $mod, 240 kS/s: $r · " python3 -I $T/sstv/compare.py $D/robot36_ref.png $D/robot36-$mod-n.ppm
      done
      # the modes of MoreModes.java: one of each kind through the receiver, then all of them straight into the decoder
      for m in martin4 robot24 bw24 mp73; do
        python3 -I $T/sstv/gen_modes.py $D $m
        $D/tap $D/$m.f32 $D/$m-usb.f32 usb 25 0 narrow
        r=$(java -cp $D/java/out SstvTest $D/$m-usb.f32 $D/$m-usb.ppm)
        report "$m über usb: $r · " python3 -I $T/sstv/compare.py $D/${m}_ref.png $D/$m-usb.ppm
      done
      for m in martin3:"Martin 3" martin4:"Martin 4" scottie3:"Scottie 3" scottie4:"Scottie 4" robot24:"Robot 24 Color" \
        bw8:"Robot 8 B&W" bw12:"Robot 12 B&W" bw24:"Robot 24 B&W" bw36:"Robot 36 B&W" sc30:"Wraase SC2-30" sc60:"Wraase SC2-60" \
        sc120:"Wraase SC2-120" p3:"Pasokon P3" p5:"Pasokon P5" p7:"Pasokon P7" mp73:MP73 mp115:MP115 mp140:MP140 mp175:MP175 \
        mr73:MR73 mr90:MR90 mr115:MR115 mr140:MR140 mr175:MR175 ml180:ML180 ml240:ML240 ml280:ML280 ml320:ML320; do
        k=${m%%:*}
        python3 -I $T/sstv/gen_modes.py $D $k
        r=$(java -Dstdout.encoding=UTF-8 -cp $D/java/out SstvTest $D/$k.f32 $D/$k.ppm)
        : > $D/$k.f32  # up to 60 MB each
        case "${r/–/-}" in ("${m#*:} "*) ;; (*) echo "   SSTV FAIL: $k erkannt als $r"; exit 1 ;; esac
        report "$r · " python3 -I $T/sstv/compare.py $D/${k}_ref.png $D/$k.ppm
      done
      # pictures without their header (cut off, or lost in noise at 0 dB), and none out of noise alone
      python3 -I $T/sstv/part.py $D ;;
    fax)
      D=$(stage fax dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $(rxlib plain -O2) -pthread
      mkdir -p $D/java
      javac -nowarn -d $D/java $ROOT/app/src/main/java/app/pocketspectra/fax/*.java $T/fax/FaxTest.java
      fx() { # name label "transmitter options" snr_db [test options ...]
        local n=$1 l=$2 g=$3 snr=$4; shift 4
        python3 -I $T/fax/gen_fax.py $D/$n.f32 $D/$n.pgm lines=60 $g >/dev/null
        # "clean" through the receiver's full input (1.92 MS/s, as the app runs fax without "Fokus");
        # the others test the decoder behind it and take the reduced input (240 kS/s, the input in
        # "Fokus"): an eighth of the samples. _full and _narrow compare the two inputs, with the
        # levels kept inside the converter (radio_tap.cpp)
        $D/tap $D/$n.f32 $D/$n-usb.f32 usb $snr 0 $(case $n in (clean) ;; (*_full) echo full-agc ;; (*_narrow) echo narrow-agc ;; (*) echo narrow ;; esac)
        # FaxTest.compare is not JIT-compiled: C2 of OpenJDK 21.0.13 (Debian) aborts the JVM while
        # compiling it (Internal Error type.cpp:1283); interpreted it gives the same result
        report "$l: " java -XX:CompileCommand=quiet -XX:CompileCommand=exclude,FaxTest::compare -cp $D/java FaxTest $D/$n-usb.f32 $D/$n.pgm $D/$n-out.pgm "$@"
      }
      fx clean "USB, SNR 25 dB" "" 25 offset=0
      fx clean_narrow "USB, SNR 25 dB, 240 kS/s" "" 25 offset=0
      fx ioc288 "IOC 288" "ioc=288" 25
      fx ppm50 "Takt +50 ppm, Schräglage korrigiert" "ppm=50" 25 slant=50
      fx ppm200 "Takt +200 ppm, Schräglage korrigiert" "ppm=200" 25 slant=200
      fx ppm_200 "Takt -200 ppm, Schräglage korrigiert" "ppm=-200" 25 slant=-200
      fx tune50 "50 Hz verstimmt" "tune=50" 25 offset=50
      fx tune_150 "150 Hz verstimmt" "tune=-150" 25 offset=-150
      fx middle "Start von Hand mitten im Bild, Rand gesucht" "skip=50.3" 25 now=1 edge=search skip=30
      fx snr10 "SNR 10 dB" "" 10
      fx snr5 "SNR 5 dB" "" 5 mae=16
      fx snr5_full "SNR 5 dB, 1,92 MS/s, ohne Übersteuerung" "" 5 mae=16
      fx snr5_narrow "SNR 5 dB, 240 kS/s, ohne Übersteuerung" "" 5 mae=16
      fx noise "nur Rauschen" "parts=" 10 expect=none
      fx tone "Startton ohne Bild" "parts=t" 25 expect=none ;;
    rtty)
      D=$(stage rtty dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $(rxlib plain -O2) -pthread
      mkdir -p $D/java
      javac -nowarn -d $D/java $ROOT/app/src/main/java/app/pocketspectra/rtty/*.java $T/rtty/RttyTest.java
      # SNR: the tap's argument is signal over noise in 48 kHz with the generator's 0.8 amplitude;
      # in the receiver's 3 kHz that is 10 dB more (+12.0 for the bandwidth, -1.9 for the amplitude)
      rt() { # name label "transmitter options" tap_snr [test options ...]
        local n=$1 l=$2 g=$3 snr=$4; shift 4
        python3 -I $T/rtty/gen_rtty.py $D/$n.f32 $D/$n.txt $g >/dev/null
        # the two plain cases through the receiver's full input (1.92 MS/s, as the app runs RTTY without
        # "Fokus"); the others test the decoder behind it and take the reduced input (240 kS/s, the input
        # in "Fokus"): an eighth of the samples. _full and _narrow compare the two inputs, with the
        # levels kept inside the converter (radio_tap.cpp)
        $D/tap $D/$n.f32 $D/$n-usb.f32 usb $snr 1800 $(case $n in (a170|a450) ;; (*_full) echo full-agc ;; (*_narrow) echo narrow-agc ;; (*) echo narrow ;; esac)
        report "$l: " java -cp $D/java RttyTest $D/$n-usb.f32 $D/$n.txt "$@"
      }
      rt a170 "45,45 Bd, 170 Hz" "" 20
      rt a170_narrow "45,45 Bd, 170 Hz, 240 kS/s" "" 20
      rt a450 "50 Bd, 450 Hz" "baud=50 shift=450" 20 baud=50 shift=450
      rt rev "umgekehrt, erkannt" "reverse=1" 20 reversed=1
      rt revfix "umgekehrt, fest eingestellt" "reverse=1 baud=50 shift=450" 20 baud=50 shift=450 polarity=reverse
      rt t20 "20 Hz zu hoch" "tune=20" 20 offset=20
      rt t_20 "20 Hz zu tief" "tune=-20" 20 offset=-20
      rt t50 "50 Hz zu hoch" "tune=50" 20 offset=50
      rt t_50 "50 Hz zu tief" "tune=-50" 20 offset=-50
      rt t_50w "450 Hz, 50 Hz zu tief" "tune=-50 baud=50 shift=450" 20 baud=50 shift=450 offset=-50
      rt b1 "Baudrate +1 %" "bauderr=1" 20
      rt b_1 "Baudrate -1 %, 450 Hz" "bauderr=-1 baud=50 shift=450" 20 baud=50 shift=450
      rt weak "Mark 10 dB schwächer" "weak=10" 20
      rt fade "Mark schwindet um bis zu 20 dB" "fade=20" 20
      rt fadew "450 Hz, Mark schwindet um bis zu 20 dB" "fade=20 baud=50 shift=450" 20 baud=50 shift=450
      rt stop1 "1 Stoppbit" "stop=1" 20
      rt stop2 "2 Stoppbits" "stop=2" 20
      rt nousos "ohne Unshift on Space" "usos=0" 20 usos=0
      rt b75 "75 Bd, 850 Hz" "baud=75 shift=850" 20 baud=75 shift=850
      rt s85 "50 Bd, 85 Hz (DDH47)" "baud=50 shift=85" 20 baud=50 shift=85
      rt pause "30 s Rauschen, Text, 120 s Rauschen" "lead=30 tail=120" -6
      for snr in -6 -10 -12 -14; do
        rt n$snr "SNR $((snr + 10)) dB in 3 kHz, 170 Hz" "repeat=2" $snr cer=$([ $snr -ge -10 ] && echo 0.01 || echo 0.15)
        rt w$snr "SNR $((snr + 10)) dB in 3 kHz, 450 Hz" "repeat=2 baud=50 shift=450" $snr baud=50 shift=450 cer=$([ $snr -ge -10 ] && echo 0.01 || echo 0.25)
      done
      for snr in -12 -14; do
        rt n${snr}_full "SNR $((snr + 10)) dB in 3 kHz, 170 Hz, 1,92 MS/s, ohne Übersteuerung" "repeat=2" $snr cer=0.15
        rt n${snr}_narrow "SNR $((snr + 10)) dB in 3 kHz, 170 Hz, 240 kS/s, ohne Übersteuerung" "repeat=2" $snr cer=0.15
      done
      python3 -I $T/rtty/gen_rtty.py $D/noise.f32 $D/noise.txt parts=none seconds=300 >/dev/null
      $D/tap $D/noise.f32 $D/noise-usb.f32 usb 0 1800 narrow
      report "nur Rauschen, 5 min, 170 Hz: " java -cp $D/java RttyTest $D/noise-usb.f32 $D/noise.txt expect=none
      report "nur Rauschen, 5 min, 450 Hz: " java -cp $D/java RttyTest $D/noise-usb.f32 $D/noise.txt expect=none baud=50 shift=450
      rt carrier "Träger in der Mitte" "parts=carrier seconds=60" 10 expect=none
      rt carrierm "Träger auf dem Mark-Ton" "parts=carrier seconds=60 tune=85" 10 expect=none ;;
    hfpacket)
      D=$(stage hfpacket dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp packet.h packet.cpp packet_fec.h packet_fec.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $(rxlib plain -O2) -pthread
      mkdir -p $D/java
      javac -nowarn -d $D/java $ROOT/app/src/main/java/app/pocketspectra/rtty/*.java $T/hfpacket/HfPacketTest.java
      # SNR as for rtty: the tap's argument plus 10 dB is the signal over the noise in 3 kHz
      hp() { # name label "transmitter options" tap_snr [test options ...]
        local n=$1 l=$2 g=$3 snr=$4; shift 4
        python3 -I $T/hfpacket/gen_hfpacket.py $D/$n.f32 $D/$n.txt $g >/dev/null
        $D/tap $D/$n.f32 $D/$n-usb.f32 usb $snr 1800 $(case $n in (plain) ;; (*_full) echo full-agc ;; (*) echo narrow ;; esac)
        report "$l: " java -cp $D/java HfPacketTest $D/$n-usb.f32 $D/$n.txt "$@"
      }
      hp plain "Pakete 300 Bd, 1,92 MS/s" "" 20
      hp t90 "90 Hz zu hoch" "tune=90" 20
      hp t_90 "90 Hz zu tief" "tune=-90" 20
      hp swap "Töne umgekehrt (LSB)" "swap=1 tune=40" 20
      hp b1 "Baudrate +0,5 %" "bauderr=0.5" 20
      hp b_1 "Baudrate -0,5 %" "bauderr=-0.5" 20
      hp weak "ein Ton 10 dB schwächer" "weak=10 repeat=3 spread=90" 10
      hp bad "ein Bit falsch" "parts=badcrc repeat=3" 20
      hp n-4 "SNR 6 dB in 3 kHz" "repeat=6 spread=90" -4
      hp n-6 "SNR 4 dB in 3 kHz" "repeat=6 spread=90" -6 min=0.9
      hp n-6_full "SNR 4 dB in 3 kHz, 1,92 MS/s" "repeat=6 spread=90" -6 min=0.9
      hp noise "nur Rauschen, 5 min" "parts=none seconds=300" 0
      hp carrier "Träger" "parts=carrier seconds=60" 10
      # FX.25 and IL2P: the bits of the nine receivers go to the C++ decoder, as in the app
      cp $T/packet/packet_tx.h $T/packet/packet_fec_tx.h $T/packet/packet_fec_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/packet_fec_test $D/packet_fec_test.cpp $(rxlib plain -O2) -pthread
      $D/packet_fec_test hftx $D/fec.tx $D/fec.want
      hf() { # name label "transmitter options" tap_snr [share]
        python3 -I $T/hfpacket/gen_hfpacket.py $D/$1.f32 $D/none.txt bits=$D/fec.tx $3 >/dev/null
        $D/tap $D/$1.f32 $D/$1-usb.f32 usb $4 1800 narrow
        java -cp $D/java HfPacketTest $D/$1-usb.f32 $D/none.txt min=0 bits=$D/$1.bits >/dev/null || true  # the plain frames in FX.25 are not in the list
        report "$2: " $D/packet_fec_test hfrx $D/$1.bits $D/fec.want ${5:-1}
      }
      hf fec "FX.25 und IL2P" "spread=90" 20
      hf fecswap "FX.25 und IL2P, Töne umgekehrt" "swap=1 tune=-60" 20
      hf fec-8 "FX.25 und IL2P, SNR 2 dB in 3 kHz" "spread=90" -8 0.95
      hf fec-10 "FX.25 und IL2P, SNR 0 dB in 3 kHz" "spread=90" -10 0.75
      java -cp $D/java HfPacketTest $D/noise-usb.f32 $D/none.txt bits=$D/noise.bits >/dev/null
      report "FX.25 und IL2P, nur Rauschen, 5 min: " $D/packet_fec_test hfrx $D/noise.bits $D/none.txt ;;
    mfsk)
      D=$(stage $t dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $(rxlib plain -O2) -pthread
      mkdir -p $D/java
      javac -nowarn -d $D/java $ROOT/app/src/main/java/app/pocketspectra/rtty/*.java $T/mfsk/MfskTest.java
      # SNR as for rtty: the tap's argument plus 10 dB is the signal over the noise in 3 kHz
      mf() { # name label "transmitter options" tap_snr [test options ...]
        local n=$1 l=$2 g=$3 snr=$4; shift 4
        python3 -I $T/mfsk/gen_mfsk.py $D/$n.f32 $D/$n.txt $g >/dev/null
        $D/tap $D/$n.f32 $D/$n-usb.f32 usb $snr 1800 $(case $n in (plain) ;; (*_full) echo full-agc ;; (*) echo narrow ;; esac)
        report "$l: " java -Dstdout.encoding=UTF-8 -cp $D/java MfskTest $D/$n-usb.f32 $D/$n.txt "$@"
        rm -f $D/$n.f32 $D/$n-usb.f32
      }
      mf plain "MFSK32" "" 20 offset=0
      mf m16 "MFSK16, 40 Hz zu hoch" "kind=16 tune=40" 20 offset=40
      mf m64 "MFSK64, 50 Hz zu tief" "kind=64 tune=-50" 20 offset=-50 tol=5
      mf m8 "MFSK8, 30 Hz zu hoch" "kind=8 tune=30" 20 kind=8 offset=30
      mf drift "MFSK16 wandert um 15 Hz" "kind=16 drift=15" 10
      mf b1 "Takt +0,02 %" "bauderr=0.02 repeat=2" 10
      mf fade "schwindet um bis zu 20 dB" "fade=20 repeat=2" 10 cer=0.01
      mf pause "60 s Rauschen, dann Text" "lead=60" -12 cer=0.01
      mf p32 "Farbbild in MFSK32, 20 Hz zu hoch" "pic=60x40C tune=20" 20 rms=25
      mf p16 "Graubild in MFSK16" "kind=16 pic=60x40" 20 rms=30
      mf p64 "Bild in MFSK64 zwischen Text in MFSK32" "pic=80x60C pickind=64" 10 rms=25
      mf p4 "Bild mit halber Punktdauer in MFSK64" "kind=64 pic=80x60Cp4" 20 rms=35
      mf pcut "Sender geht im Bild aus" "kind=64 pic=80x240C cut=0.5" 10 rms=30 part=0.5
      mf n16 "MFSK16, SNR -10 dB in 3 kHz" "kind=16 repeat=2" -20 cer=0.03
      mf n32 "MFSK32, SNR -7 dB in 3 kHz" "repeat=2" -17 cer=0.03
      mf n32_full "MFSK32, SNR -7 dB in 3 kHz, 1,92 MS/s" "repeat=2" -17 cer=0.03
      mf n64 "MFSK64, SNR -4 dB in 3 kHz" "kind=64 repeat=2" -14 cer=0.03
      mf idle "Sendung ohne Text" "parts=idle seconds=60" 10 expect=none
      mf carrier "Träger" "parts=carrier seconds=60" 10 expect=none
      mf noise "10 min Rauschen" "parts=none seconds=600" 0 expect=none
      python3 -I $T/mfsk/gen_mfsk.py $D/n8.f32 $D/n8.txt parts=none seconds=600 >/dev/null
      $D/tap $D/n8.f32 $D/n8-usb.f32 usb 0 1800 narrow
      report "10 min Rauschen, MFSK8: " java -Dstdout.encoding=UTF-8 -cp $D/java MfskTest $D/n8-usb.f32 $D/n8.txt kind=8 expect=none
      rm -f $D/n8*.f32 ;;
    freedv)
      D=$H/freedv; mkdir -p $D
      # codec2 as the app builds it (CMakeLists.txt), with the FreeDV modems
      C2=$ROOT/third_party/codec2
      C2DEF="-DCODEC2_MODE_EN_DEFAULT=0 -DCODEC2_MODE_3200_EN=1 -DCODEC2_MODE_1600_EN=1 -DCODEC2_MODE_1300_EN=1 -DCODEC2_MODE_700C_EN=1 -DFREEDV_MODE_EN_DEFAULT=0 -DFREEDV_MODE_1600_EN=1 -DFREEDV_MODE_700C_EN=1 -DFREEDV_MODE_700D_EN=1 -DFREEDV_MODE_700E_EN=1"
      grep -o '[$]{C2}/[a-z]*/[A-Za-z0-9_]*[.]c' $APP/CMakeLists.txt | sed 's/^[$]{C2}.//; s/[.]c$//' | xargs -P "$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)" -I{} sh -c 'gcc -O2 -w '"$C2DEF"' -DGIT_HASH=\"1.2.0\" -I'$C2'/src -I'$C2'/generated -c '$C2'/{}.c -o '$D'/c2_$(basename {}).o'
      RA=$ROOT/third_party/rade; RAI="-I$RA -I$RA/opus/include -I$RA/opus/dnn -I$RA/opus/celt -I$RA/opus/silk -I$RA/opus -I$RA/src"
      ls $RA/src/*.c $RA/opus/dnn/*.c | xargs -P "$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)" -I{} sh -c "gcc -O3 -w -DHAVE_CONFIG_H $RAI -c {} -o $D/ra_\$(basename {}).o"
      L=$(rxlib plain -O2)
      g++ -O2 -std=c++17 -I$(dirname $L) -I$C2/src -I$C2/generated $RAI -o $D/t $T/freedv/freedv_test.cpp $APP/freedv_rx.cpp $L $D/c2_*.o $D/ra_*.o -pthread -lm
      # one process per mode and one for the rest, side by side
      printf '%s\n' 0 1 2 3 4 5 6 | xargs -P "$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)" -I{} sh -c "$D/t {} $T/data > $D/{}.txt || echo failed >> $D/{}.txt"
      cat $D/[0-6].txt; ! grep -q '^failed' $D/[0-6].txt ;;
    psk | navtex | olivia | domino | mt63)
      D=$(stage $t dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $(rxlib plain -O2) -pthread
      mkdir -p $D/java
      javac -nowarn -d $D/java $ROOT/app/src/main/java/app/pocketspectra/rtty/*.java $T/psk/TextTest.java
      # SNR as for rtty: the tap's argument plus 10 dB is the signal over the noise in 3 kHz
      tt() { # name label "transmitter options" tap_snr [test options ...]
        local n=$1 l=$2 g=$3 snr=$4; shift 4
        python3 -I $T/$t/gen_$t.py $D/$n.f32 $D/$n.txt $g >/dev/null
        $D/tap $D/$n.f32 $D/$n-usb.f32 usb $snr $width $(case $n in (plain) ;; (*_full) echo full-agc ;; (*) echo narrow ;; esac)
        report "$l: " java -Dstdout.encoding=UTF-8 -cp $D/java TextTest $t $D/$n-usb.f32 $D/$n.txt "$@"
      }
      width=1800; [ $t = mt63 ] && width=2700
      if [ $t = psk ]; then
        # a character may be wrong where the transmitter switches off
        tt plain "PSK31" "" 20 cer=0.01 offset=0
        tt t25 "25 Hz zu hoch" "tune=25" 20 cer=0.01 offset=25
        tt t_25 "25 Hz zu tief" "tune=-25" 20 cer=0.01 offset=-25
        tt drift "wandert um 20 Hz" "drift=20" 20 cer=0.01 offset=20
        tt b1 "Baudrate +0,5 %" "bauderr=0.5" 20 cer=0.01
        tt b_1 "Baudrate -0,5 %" "bauderr=-0.5" 20 cer=0.01
        tt fade "schwindet um bis zu 20 dB" "fade=20" 20 cer=0.01
        tt other "zweites Signal 70 Hz höher" "other=70" 20 cer=0.01 offset=0
        tt other2 "zweites Signal 100 Hz tiefer" "other=-100" 20 cer=0.01 offset=0
        tt b63 "PSK63" "baud=62.5" 20 baud=62.5 cer=0.01
        tt b125 "PSK125" "baud=125" 20 baud=125 cer=0.015
        tt pause "30 s Rauschen, Text, 120 s Rauschen" "lead=30 tail=120" -6 cer=0.01
        tt n-15 "SNR -5 dB in 3 kHz" "repeat=2" -15 cer=0.01
        tt n-18 "SNR -8 dB in 3 kHz" "repeat=2" -18 cer=0.03
        tt n-20 "SNR -10 dB in 3 kHz" "repeat=2" -20 cer=0.08
        tt n-18_full "SNR -8 dB in 3 kHz, 1,92 MS/s" "repeat=2" -18 cer=0.03
        tt idle "Umtastung ohne Text" "parts=idle seconds=60" 10 expect=none
      elif [ $t = olivia ]; then
        # each a run of its own, as many at once as there are cores; the output in order at the end
        O= R=0 C=$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)
        ol() {
          local n=$1 l=$2 g=$3 snr=$4; shift 4
          while [ $(jobs -rp | wc -l) -ge $C ]; do wait -n || true; done
          (olt $n "$l" "$g" $snr "$@") > $D/$n.log 2>&1 && touch $D/$n.good &
          O="$O $n"
        }
        rm -f $D/*.good
        olt() { local n=$1 l=$2 g=$3 snr=$4; shift 4; tt $n "$l" "$g" $snr $(for w in $g; do case $w in (tones=*|bw=*|contestia=*) echo $w ;; esac; done) "$@"; }
        ol plain "Olivia 32/1000" "tones=32 bw=1000" 20 offset=0 tol=8
        ol o8 "Olivia 8/250, 40 Hz zu hoch" "tones=8 bw=250 tune=40" 20 offset=40 tol=8
        ol o16 "Olivia 16/500, 80 Hz zu tief" "tones=16 bw=500 tune=-80" 20 offset=-80 tol=8
        ol o4 "Olivia 4/1000" "tones=4 bw=1000" 20
        ol o64 "Olivia 64/1000" "tones=64 bw=1000" 20
        ol o4n "Olivia 4/125" "tones=4 bw=125" 20
        ol c16 "Contestia 16/500, 37 Hz zu tief" "tones=16 bw=500 contestia=1 tune=-37" 20 offset=-37 tol=8
        ol c4 "Contestia 4/250" "tones=4 bw=250 contestia=1" 20
        ol latin "Umlaute" "tones=16 bw=500 latin=1" 20
        ol drift "wandert um 20 Hz" "tones=16 bw=500 drift=20" 0
        ol b1 "Takt +0,05 %" "tones=16 bw=500 bauderr=0.05" 0
        ol fade "schwindet um bis zu 20 dB" "tones=16 bw=500 fade=20" 10 cer=0.01
        ol pause "60 s Rauschen, dann Text" "tones=16 bw=500 lead=60" -15
        ol n-21 "32/1000, SNR -11 dB in 3 kHz" "tones=32 bw=1000" -21 cer=0.03
        ol n-22_full "32/1000, SNR -12 dB in 3 kHz, 1,92 MS/s" "tones=32 bw=1000" -22 cer=0.05
        ol n-23 "8/250, SNR -13 dB in 3 kHz" "tones=8 bw=250" -23 cer=0.05
        ol idle "Sendung ohne Text" "tones=16 bw=500 parts=idle seconds=60" 10 expect=none
        wait
        for n in $O; do cat $D/$n.log; [ -f $D/$n.good ] || R=1; done
        [ $R = 0 ]
      elif [ $t = domino ]; then
        # each a run of its own, as many at once as there are cores; the output in order at the end
        O= R=0 C=$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)
        # some characters may come where the transmitter switches on and off, more with the deep interleaver
        do_() { # name label mode "transmitter options" tap_snr [test options ...]
          local n=$1 l=$2 m=$3 g=$4 snr=$5; shift 5
          case $m in # symbol rate, tone spacing, interleaver and code
            DOMINO_8) g="baud=8000/1024 spread=2 $g" ;;
            *_11) g="baud=11025/1024 $g" ;;
            *_16) g="baud=8000/512 $g" ;;
            *_22) g="baud=11025/512 $g" ;;
            DOMINO_44) g="baud=11025/256 spread=2 $g" ;;
            THOR_8) g="baud=8000/1024 spread=2 $g" ;;
            THOR_25X4) g="baud=25 spread=4 $g" ;;
            THOR_50X1) g="baud=50 $g" ;;
          esac
          local junk=4
          case $m in (THOR_25X4 | THOR_50X1) g="depth=50 k=15 $g" junk=25 ;; (THOR_*) g="depth=10 $g" ;; esac
          while [ $(jobs -rp | wc -l) -ge $C ]; do wait -n || true; done
          (tt $n "$l" "mode=$m $g" $snr mode=$m junk=$junk "$@") > $D/$n.log 2>&1 && touch $D/$n.good &
          O="$O $n"
        }
        rm -f $D/*.good
        do_ plain "DominoEX 11" DOMINO_11 "" 20 offset=0
        do_ d8 "DominoEX 8, 30 Hz zu hoch" DOMINO_8 "tune=30" 20 offset=30
        do_ d16 "DominoEX 16, 60 Hz zu tief" DOMINO_16 "tune=-60" 20 offset=-60
        do_ d44 "DominoEX 44" DOMINO_44 "" 20
        do_ f11 "DominoEX 11 FEC" FEC_11 "" 20
        do_ t8 "Thor 8" THOR_8 "" 20
        do_ t11 "Thor 11, 50 Hz zu tief" THOR_11 "tune=-50" 20 offset=-50
        do_ t16 "Thor 16, 80 Hz zu hoch" THOR_16 "tune=80" 20 offset=80
        do_ t22 "Thor 22" THOR_22 "" 20
        do_ t25 "Thor 25x4" THOR_25X4 "" 20
        do_ t50 "Thor 50x1" THOR_50X1 "" 20
        do_ latin "Umlaute" DOMINO_11 "latin=1" 20
        do_ latint "Umlaute, Thor" THOR_16 "latin=1" 20
        do_ sec "zweiter Text" DOMINO_11 "second=1" 20 "second=DL0XYZ JN47 DL0XYZ"
        do_ sect "zweiter Text, Thor" THOR_16 "second=1" 20 "second=DL0XYZ JN47 DL0XYZ"
        do_ drift "wandert um 15 Hz" DOMINO_16 "drift=15" 10
        do_ b1 "Takt +0,05 %" THOR_16 "bauderr=0.05" 10
        do_ b_1 "Takt -0,05 %" DOMINO_16 "bauderr=-0.05" 10
        do_ fade "Thor 16, schwindet um bis zu 20 dB" THOR_16 "fade=20" 10 cer=0.03
        do_ echo "Echo 15 ms später" DOMINO_16 "echo=15" 10
        do_ jam "Träger im Signal, 6 dB stärker" THOR_16 "jam=6" 20 cer=0.03
        do_ pause "60 s Rauschen, dann Text" THOR_16 "lead=60" -15
        do_ n-20 "DominoEX 11, SNR -10 dB in 3 kHz" DOMINO_11 "" -20 cer=0.03
        do_ n-20_full "DominoEX 11, SNR -10 dB in 3 kHz, 1,92 MS/s" DOMINO_11 "" -20 cer=0.03
        do_ n-22 "Thor 11, SNR -12 dB in 3 kHz" THOR_11 "" -22 cer=0.03
        do_ n-20t "Thor 16, SNR -10 dB in 3 kHz" THOR_16 "" -20 cer=0.03
        do_ n-17 "Thor 50x1, SNR -7 dB in 3 kHz" THOR_50X1 "" -17 cer=0.03
        do_ idle "Sendung ohne Text" DOMINO_11 "parts=idle seconds=60" 10 expect=none maxchars=5
        do_ idlet "Thor-Sendung ohne Text" THOR_16 "parts=idle seconds=60" 10 expect=none maxchars=3
        do_ noiset "nur Rauschen, 10 min, Thor 16" THOR_16 "parts=none seconds=600" 0 expect=none
        do_ noisef "nur Rauschen, 10 min, Thor 50x1" THOR_50X1 "parts=none seconds=600" 0 expect=none
        do_ carriert "Träger, Thor 16" THOR_16 "parts=carrier seconds=60" 10 expect=none
        wait
        for n in $O; do cat $D/$n.log; [ -f $D/$n.good ] || R=1; done
        [ $R = 0 ]
      elif [ $t = mt63 ]; then
        # a character may be wrong where the transmitter begins
        for b in 500 1000 2000; do for i in 0 1; do
          tt m$b-$i "$b Hz, $([ $i = 1 ] && echo lang || echo kurz)" "bw=$b long=$i" 20 bw=$b long=$i offset=0 cer=0.01
        done; done
        tt t45 "500 Hz, 45 Hz zu hoch" "bw=500 tune=45" 20 bw=500 offset=45 cer=0.01
        tt t_90 "1000 Hz, 90 Hz zu tief" "tune=-90" 20 offset=-90 cer=0.01
        tt t150 "2000 Hz, 150 Hz zu hoch" "bw=2000 tune=150" 20 bw=2000 offset=150 cer=0.01
        tt utf "Umlaute (UTF-8)" "text=utf8" 20 cer=0.01
        tt latin "Umlaute (Latin-1)" "text=latin1" 20 cer=0.01
        tt drift "wandert um 5 Hz" "drift=5" 5 cer=0.01
        tt b1 "Takt +0,05 %" "bauderr=0.05" 5 cer=0.01
        tt b_1 "Takt -0,05 %" "bauderr=-0.05" 5 cer=0.01
        tt fade "schwindet um bis zu 15 dB" "fade=15" 10 cer=0.01
        tt selective "Lücke von 30 dB wandert durch das Signal" "selective=30" 10 cer=0.01
        tt tone "Träger im Signal, 10 dB stärker" "carrier=10" 10 cer=0.01
        tt crash "Knackser, 20 dB stärker" "crash=20" 10 cer=0.01
        tt pause "60 s Rauschen, dann Text" "lead=60" -12 cer=0.01
        tt n500 "500 Hz, SNR -9 dB in 3 kHz" "bw=500" -19 bw=500 cer=0.05
        tt n1000 "1000 Hz, SNR -7 dB in 3 kHz" "repeat=2" -17 cer=0.05
        tt n1000_full "1000 Hz, SNR -7 dB in 3 kHz, 1,92 MS/s" "repeat=2" -17 cer=0.05
        tt n2000 "2000 Hz, SNR -4 dB in 3 kHz" "bw=2000 repeat=2" -14 bw=2000 cer=0.05
        tt idle "Sendung ohne Text" "parts=idle seconds=60" 10 expect=none
      else
        tt plain "NAVTEX" "" 20 offset=0
        tt t50 "50 Hz zu hoch" "tune=50" 20 offset=50 tol=8
        tt t_90 "90 Hz zu tief" "tune=-90" 20 offset=-90 tol=8
        tt rev "Töne umgekehrt" "reverse=1" 20 reversed=1
        tt b1 "Baudrate +0,3 %" "bauderr=0.3" 20
        tt b_1 "Baudrate -0,3 %" "bauderr=-0.3" 20
        tt weak "oberer Ton 10 dB schwächer" "weak=10" 20
        tt burst "alle 2 s 0,2 s weg" "burst=200" 20
        tt short "nur 2 s Gleichlauf" "phasing=2" 20
        tt pause "30 s Rauschen, Text, 120 s Rauschen" "lead=30 tail=120" -6
        tt n-14 "SNR -4 dB in 3 kHz" "" -14 cer=0.01
        tt n-16 "SNR -6 dB in 3 kHz" "" -16 cer=0.02
        tt n-16_full "SNR -6 dB in 3 kHz, 1,92 MS/s" "" -16 cer=0.02
        tt phasing "Gleichlauf ohne Text" "parts=phasing seconds=60" 10 expect=none
      fi
      tt noise "nur Rauschen, 10 min" "parts=none seconds=600" 0 expect=none
      tt carrier "Träger" "parts=carrier seconds=60" 10 expect=none ;;
    hell)
      D=$(stage hell dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $(rxlib plain -O2) -pthread
      mkdir -p $D/java
      javac -nowarn -d $D/java $ROOT/app/src/main/java/app/pocketspectra/rtty/*.java $T/hell/HellTest.java
      # SNR as for rtty: the tap's argument plus 10 dB is the full tone over the noise in 3 kHz.
      # Each run on its own, as many at once as there are cores; the output in order at the end.
      he() { # name mode label "transmitter options" tap_snr [test options ...]
        local n=$1 m=$2 l=$3 g=$4 snr=$5; shift 5
        python3 -I $T/hell/gen_hell.py $D/$n.f32 $D/$n.txt mode=$m $g >/dev/null
        $D/tap $D/$n.f32 $D/$n-usb.f32 usb $snr 1800 $(case $n in (*_full) echo full-agc ;; (*) echo narrow ;; esac)
        report "$l: " java -Dstdout.encoding=UTF-8 -cp $D/java HellTest $D/$n-usb.f32 $D/$n.txt mode=$m "$@"
      }
      rm -f $D/*.good
      O= R=0 C=$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)
      hell() {
        while [ $(jobs -rp | wc -l) -ge $C ]; do wait -n || true; done
        (he "$@") > $D/$1.log 2>&1 && touch $D/$1.good &
        O="$O $1"
      }
      hell plain FELD "Feld-Hell" "" 20 pgm=$D/plain.pgm
      hell t30 FELD "Feld-Hell, 30 Hz zu hoch" "tune=30" 20
      hell t_40 FELD "Feld-Hell, 40 Hz zu tief" "tune=-40" 20
      hell clock FELD "Feld-Hell, Takt +0,1 %" "clock=0.1" 20 pgm=$D/clock.pgm
      hell fade FELD "Feld-Hell, schwindet um bis zu 12 dB" "fade=12" 20
      hell n-10 FELD "Feld-Hell, SNR 0 dB in 3 kHz" "repeat=2" -10 cer=0.02 pgm=$D/n-10.pgm
      hell n-13 FELD "Feld-Hell, SNR -3 dB in 3 kHz" "repeat=2" -13 cer=0.1 pgm=$D/n-13.pgm
      hell n-10_full FELD "Feld-Hell, SNR 0 dB in 3 kHz, 1,92 MS/s" "repeat=2" -10 cer=0.03
      hell slow SLOW "Slow-Hell, SNR -9 dB in 3 kHz" "text=DL0XYZ" -19 cer=0.2
      hell x5 X5 "Hell X5" "repeat=3" 20
      hell f105 FSK105 "FSK-Hell 105" "" 20 pgm=$D/f105.pgm
      hell f105n FSK105 "FSK-Hell 105, SNR 0 dB in 3 kHz" "repeat=2" -10 cer=0.05 pgm=$D/f105n.pgm
      hell f245 FSK245 "FSK-Hell 245" "" 20
      hell f245s FSK245 "FSK-Hell 245 mit 122,5 Hz Shift, 20 Hz zu hoch" "shift=122.5 tune=20" 20
      hell f245i FSK245 "FSK-Hell 245, Töne umgekehrt" "invert=1" 20 invert=1
      hell h80 HELL80 "Hell 80" "repeat=2" 20
      hell noise FELD "nur Rauschen, 10 min, Feld-Hell" "parts=none seconds=600" 0 expect=none
      hell noisef FSK105 "nur Rauschen, 10 min, FSK-Hell 105" "parts=none seconds=600" 0 expect=none
      hell noise8 HELL80 "nur Rauschen, 10 min, Hell 80" "parts=none seconds=600" 0 expect=none
      wait
      for n in $O; do cat $D/$n.log; [ -f $D/$n.good ] || R=1; done
      [ $R = 0 ] ;;
    dcf77)
      D=$(stage dcf77 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/dcf77/dcf77_rx.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/rx $D/dcf77_rx.cpp $(rxlib plain -O2) -pthread
      mkdir -p $D/java
      javac -nowarn -d $D/java $ROOT/app/src/main/java/app/pocketspectra/timecode/*.java $T/dcf77/Dcf77Test.java
      # Each run sends from second 45 of a minute: the second clock locks within ~10 s, the next minute
      # decodes, the one after confirms it. snr: carrier over noise in the 500 Hz CW channel (default 30 dB).
      dc() { # name label "transmitter options" [test options ...]
        local n=$1 l=$2 g=$3; shift 3
        report "$l: " bash -c "$D/rx $D/$n.txt $g | java -cp $D/java Dcf77Test $D/$n.txt $*"
      }
      dc nmrr "2022-01-01 20:38 (veröffentlichtes Beispiel)" "start=2022-01-01T19:36:45"
      dc year "Jahreswechsel, 20 Hz zu hoch" "start=2026-12-31T22:57:45 df=20" offset=20
      dc feb29 "29. Februar 2028, 20 Hz zu tief" "start=2028-02-29T22:57:45 df=-20" offset=-20
      dc cest "MEZ -> MESZ mit Ankündigung, 50 Hz zu hoch" "start=2026-03-29T00:57:45 df=50" offset=50
      dc cet "MESZ -> MEZ mit Ankündigung, 50 Hz zu tief" "start=2026-10-25T00:57:45 df=-50" offset=-50
      dc leap "Schaltsekunde 2016-12-31, Rufbit" "start=2016-12-31T23:57:45 seconds=152 call=1"
      dc nopm "ohne Phasenmodulation" "start=2026-06-10T09:57:45 pm=0"
      dc fade "Schwund bis 20 dB, 30 s" "start=2026-06-10T09:57:45 seconds=210 snr=25 fade=20:30" min=2
      dc imp "Impulsstörungen 5/s" "start=2026-06-10T09:57:45 seconds=210 snr=25 impulses=5" min=2
      dc weak "schwach (5 dB in 500 Hz), 35 Hz zu tief" "start=2026-07-31T21:57:45 seconds=210 snr=5 df=-35" min=2 offset=-35
      dc gap "60 s ohne Signal, danach wieder; Stick-Takt 150 ppm daneben" "start=2026-06-10T09:57:45 seconds=400 gap=140:60 ppm=150" min=2
      dc noise "nur Rauschen, 4 min" "carrier=none seconds=240" expect=none
      dc plain "Träger ohne Absenkungen, 4 min" "carrier=plain seconds=240" expect=none ;;
    apt)
      D=$(stage apt dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/sstv/radio_tap.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/radio_tap.cpp $(rxlib plain -O2) -pthread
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
    ft8)
      D=$(stage ft8 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp ft8_rx.h ft8_rx.cpp wspr.h wspr.cpp js8.h js8.cpp js8_tables.h q65.h q65.cpp msk144.h msk144.cpp msk144_tables.h fst4.h fst4.cpp fst4_tables.h)
      F=$ROOT/third_party/ft8_lib
      cp $T/dsp/audio_out.h $T/ft8/ft8_path.h $T/ft8/ft8_test.cpp $T/ft8/ft8_file.cpp $D/
      # ft8_lib as in app/src/main/cpp/CMakeLists.txt: quiet, its KISS FFT under its own names
      mkdir -p $D/lib
      for c in $F/ft8/*.c $F/common/monitor.c $F/fft/*.c; do
        gcc -O2 -w -I$F "-DLOG_PRINTF(...)=((void)0)" -Dkiss_fft=ft8_kiss_fft -Dkiss_fft_alloc=ft8_kiss_fft_alloc -Dkiss_fft_stride=ft8_kiss_fft_stride \
          -Dkiss_fft_cleanup=ft8_kiss_fft_cleanup -Dkiss_fft_next_fast_size=ft8_kiss_fft_next_fast_size -c $c -o $D/lib/$(basename $c .c).o
      done
      for c in q65 qracodes pdmath npfwht qra15_65_64_irr_e23; do gcc -O2 -w -c $ROOT/third_party/q65/$c.c -o $D/lib/code_$c.o; done
      for p in ft8_test ft8_file; do
        g++ -O2 -std=c++17 -I$D -I$F -I$ROOT/third_party -o $D/$p $D/$p.cpp $D/ft8_rx.cpp $D/wspr.cpp $D/js8.cpp $D/q65.cpp $D/msk144.cpp $D/fst4.cpp $(rxlib plain -O2) $D/lib/*.o -pthread
      done
      $D/ft8_test ;;
    wspr)
      D=$(stage wspr dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp ft8_rx.h ft8_rx.cpp wspr.h wspr.cpp js8.h js8.cpp js8_tables.h q65.h q65.cpp msk144.h msk144.cpp msk144_tables.h fst4.h fst4.cpp fst4_tables.h)
      F=$ROOT/third_party/ft8_lib
      cp $T/dsp/audio_out.h $T/ft8/ft8_path.h $T/ft8/wspr_test.cpp $D/
      # ft8_lib as in app/src/main/cpp/CMakeLists.txt: quiet, its KISS FFT under its own names
      mkdir -p $D/lib
      for c in $F/ft8/*.c $F/common/monitor.c $F/fft/*.c; do
        gcc -O2 -w -I$F "-DLOG_PRINTF(...)=((void)0)" -Dkiss_fft=ft8_kiss_fft -Dkiss_fft_alloc=ft8_kiss_fft_alloc -Dkiss_fft_stride=ft8_kiss_fft_stride \
          -Dkiss_fft_cleanup=ft8_kiss_fft_cleanup -Dkiss_fft_next_fast_size=ft8_kiss_fft_next_fast_size -c $c -o $D/lib/$(basename $c .c).o
      done
      for c in q65 qracodes pdmath npfwht qra15_65_64_irr_e23; do gcc -O2 -w -c $ROOT/third_party/q65/$c.c -o $D/lib/code_$c.o; done
      g++ -O2 -std=c++17 -I$D -I$F -I$ROOT/third_party -o $D/wspr_test $D/wspr_test.cpp $D/ft8_rx.cpp $D/wspr.cpp $D/js8.cpp $D/q65.cpp $D/msk144.cpp $D/fst4.cpp $(rxlib plain -O2) $D/lib/*.o -pthread
      # the parts have nothing to do with each other: side by side, their output in order
      P=
      for p in 1 2 3 4; do $D/wspr_test $p > $D/part$p.txt & P="$P $!"; done
      R=0
      for p in $P; do wait $p || R=1; done
      cat $D/part?.txt
      [ $R = 0 ] ;;
    js8)
      D=$(stage js8 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp ft8_rx.h ft8_rx.cpp wspr.h wspr.cpp js8.h js8.cpp js8_tables.h q65.h q65.cpp msk144.h msk144.cpp msk144_tables.h fst4.h fst4.cpp fst4_tables.h)
      F=$ROOT/third_party/ft8_lib
      cp $T/dsp/audio_out.h $T/ft8/ft8_path.h $T/js8/js8_test.cpp $D/
      # ft8_lib as in app/src/main/cpp/CMakeLists.txt: quiet, its KISS FFT under its own names
      mkdir -p $D/lib
      for c in $F/ft8/*.c $F/common/monitor.c $F/fft/*.c; do
        gcc -O2 -w -I$F "-DLOG_PRINTF(...)=((void)0)" -Dkiss_fft=ft8_kiss_fft -Dkiss_fft_alloc=ft8_kiss_fft_alloc -Dkiss_fft_stride=ft8_kiss_fft_stride \
          -Dkiss_fft_cleanup=ft8_kiss_fft_cleanup -Dkiss_fft_next_fast_size=ft8_kiss_fft_next_fast_size -c $c -o $D/lib/$(basename $c .c).o
      done
      for c in q65 qracodes pdmath npfwht qra15_65_64_irr_e23; do gcc -O2 -w -c $ROOT/third_party/q65/$c.c -o $D/lib/code_$c.o; done
      g++ -O2 -std=c++17 -I$D -I$F -I$ROOT/third_party -o $D/js8_test $D/js8_test.cpp $D/ft8_rx.cpp $D/wspr.cpp $D/js8.cpp $D/q65.cpp $D/msk144.cpp $D/fst4.cpp $(rxlib plain -O2) $D/lib/*.o -pthread
      # the parts have nothing to do with each other: side by side, their output in order
      P=
      for p in 1 2 3 4; do $D/js8_test $p $T/js8/vectors.txt > $D/part$p.txt & P="$P $!"; done
      R=0
      for p in $P; do wait $p || R=1; done
      cat $D/part?.txt
      [ $R = 0 ] ;;
    q65)
      D=$(stage q65 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp ft8_rx.h ft8_rx.cpp wspr.h wspr.cpp js8.h js8.cpp js8_tables.h q65.h q65.cpp msk144.h msk144.cpp msk144_tables.h fst4.h fst4.cpp fst4_tables.h)
      F=$ROOT/third_party/ft8_lib
      cp $T/dsp/audio_out.h $T/ft8/ft8_path.h $T/q65/q65_test.cpp $D/
      # ft8_lib as in app/src/main/cpp/CMakeLists.txt: quiet, its KISS FFT under its own names
      mkdir -p $D/lib
      for c in $F/ft8/*.c $F/common/monitor.c $F/fft/*.c; do
        gcc -O2 -w -I$F "-DLOG_PRINTF(...)=((void)0)" -Dkiss_fft=ft8_kiss_fft -Dkiss_fft_alloc=ft8_kiss_fft_alloc -Dkiss_fft_stride=ft8_kiss_fft_stride \
          -Dkiss_fft_cleanup=ft8_kiss_fft_cleanup -Dkiss_fft_next_fast_size=ft8_kiss_fft_next_fast_size -c $c -o $D/lib/$(basename $c .c).o
      done
      for c in q65 qracodes pdmath npfwht qra15_65_64_irr_e23; do gcc -O2 -w -c $ROOT/third_party/q65/$c.c -o $D/lib/code_$c.o; done
      g++ -O2 -std=c++17 -I$D -I$F -I$ROOT/third_party -o $D/q65_test $D/q65_test.cpp $D/ft8_rx.cpp $D/wspr.cpp $D/js8.cpp $D/q65.cpp $D/msk144.cpp $D/fst4.cpp $(rxlib plain -O2) $D/lib/*.o -pthread
      # the parts have nothing to do with each other: side by side, their output in order
      P=
      for p in 1 2 3 4; do $D/q65_test $p $T/q65/vectors.txt > $D/part$p.txt & P="$P $!"; done
      R=0
      for p in $P; do wait $p || R=1; done
      cat $D/part?.txt
      [ $R = 0 ] ;;
    msk144)
      D=$(stage msk144 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp ft8_rx.h ft8_rx.cpp wspr.h wspr.cpp js8.h js8.cpp js8_tables.h q65.h q65.cpp msk144.h msk144.cpp msk144_tables.h fst4.h fst4.cpp fst4_tables.h)
      F=$ROOT/third_party/ft8_lib
      cp $T/dsp/audio_out.h $T/ft8/ft8_path.h $T/msk144/msk144_test.cpp $D/
      # ft8_lib as in app/src/main/cpp/CMakeLists.txt: quiet, its KISS FFT under its own names
      mkdir -p $D/lib
      for c in $F/ft8/*.c $F/common/monitor.c $F/fft/*.c; do
        gcc -O2 -w -I$F "-DLOG_PRINTF(...)=((void)0)" -Dkiss_fft=ft8_kiss_fft -Dkiss_fft_alloc=ft8_kiss_fft_alloc -Dkiss_fft_stride=ft8_kiss_fft_stride \
          -Dkiss_fft_cleanup=ft8_kiss_fft_cleanup -Dkiss_fft_next_fast_size=ft8_kiss_fft_next_fast_size -c $c -o $D/lib/$(basename $c .c).o
      done
      for c in q65 qracodes pdmath npfwht qra15_65_64_irr_e23; do gcc -O2 -w -c $ROOT/third_party/q65/$c.c -o $D/lib/code_$c.o; done
      g++ -O2 -std=c++17 -I$D -I$F -I$ROOT/third_party -o $D/msk144_test $D/msk144_test.cpp $D/ft8_rx.cpp $D/wspr.cpp $D/js8.cpp $D/q65.cpp $D/msk144.cpp $D/fst4.cpp $(rxlib plain -O2) $D/lib/*.o -pthread
      # the parts have nothing to do with each other: side by side, their output in order
      P=
      for p in 1 2 3 4; do $D/msk144_test $p $T/msk144/vectors.txt > $D/part$p.txt & P="$P $!"; done
      R=0
      for p in $P; do wait $p || R=1; done
      cat $D/part?.txt
      [ $R = 0 ] ;;
    fst4)
      D=$(stage fst4 dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h dfm.cpp dfm.h m10.cpp m10.h m20.cpp m20.h sonde_fsk.cpp sonde_fsk.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp ft8_rx.h ft8_rx.cpp wspr.h wspr.cpp js8.h js8.cpp js8_tables.h q65.h q65.cpp msk144.h msk144.cpp msk144_tables.h fst4.h fst4.cpp fst4_tables.h)
      F=$ROOT/third_party/ft8_lib
      cp $T/dsp/audio_out.h $T/ft8/ft8_path.h $T/fst4/fst4_test.cpp $D/
      # ft8_lib as in app/src/main/cpp/CMakeLists.txt: quiet, its KISS FFT under its own names
      mkdir -p $D/lib
      for c in $F/ft8/*.c $F/common/monitor.c $F/fft/*.c; do
        gcc -O2 -w -I$F "-DLOG_PRINTF(...)=((void)0)" -Dkiss_fft=ft8_kiss_fft -Dkiss_fft_alloc=ft8_kiss_fft_alloc -Dkiss_fft_stride=ft8_kiss_fft_stride \
          -Dkiss_fft_cleanup=ft8_kiss_fft_cleanup -Dkiss_fft_next_fast_size=ft8_kiss_fft_next_fast_size -c $c -o $D/lib/$(basename $c .c).o
      done
      for c in q65 qracodes pdmath npfwht qra15_65_64_irr_e23; do gcc -O2 -w -c $ROOT/third_party/q65/$c.c -o $D/lib/code_$c.o; done
      g++ -O2 -std=c++17 -I$D -I$F -I$ROOT/third_party -o $D/fst4_test $D/fst4_test.cpp $D/ft8_rx.cpp $D/wspr.cpp $D/js8.cpp $D/q65.cpp $D/msk144.cpp $D/fst4.cpp $(rxlib plain -O2) $D/lib/*.o -pthread
      # the parts have nothing to do with each other: side by side, their output in order
      P=
      for p in 1 2 3 4; do $D/fst4_test $T/fst4/vectors.txt $p > $D/part$p.txt & P="$P $!"; done
      R=0
      for p in $P; do wait $p || R=1; done
      cat $D/part?.txt
      [ $R = 0 ] ;;
    pager)
      host_tools
      D=$(stage pager dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/pager/tap_test.cpp $T/pager/wide_test.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/tap $D/tap_test.cpp $(rxlib plain -O2) -pthread
      for baud in 512 1200 2400; do
        python3 -I $T/pager/pocsag_gen.py $D/p$baud.cu8 1234567 3 "Hallo Pocket Spectra $baud Baud" $baud 250000
        rm -f $D/fifo; mkfifo $D/fifo
        $H/multimon/multimon-ng -q -t raw -a POCSAG512 -a POCSAG1200 -a POCSAG2400 -a FLEX -e -u -C DE $D/fifo > $D/out$baud.txt 2>&1 &
        sleep 0.2; $D/tap $D/p$baud.cu8 $D/fifo 250000 2>/dev/null; wait
        echo "   $(cat $D/out$baud.txt)"
        grep -q "Address: 1234567 .*Hallo Pocket Spectra $baud Baud" $D/out$baud.txt || { echo "   FAIL POCSAG $baud: Text nicht empfangen"; exit 1; }
      done
      echo "   OK   POCSAG 512/1200/2400: Adresse und Text"
      # wideband: two channels of one stick window at once, each into its own multimon-ng; the stick's
      # centre moves in between without a restart
      g++ -O2 -std=c++17 -I$D -o $D/wide $D/wide_test.cpp $D/dsp.cpp $D/pager_multi.cpp $D/fifo_writer.cpp -pthread
      python3 -I $T/pager/pocsag_gen.py $D/wa.cu8 1234567 3 "Breitband Kanal A 1200 Baud" 1200 250000
      python3 -I $T/pager/pocsag_gen.py $D/wb.cu8 654321 3 "Breitband Kanal B 2400 Baud" 2400 -150000
      for c in a b c; do
        rm -f $D/fifo$c; mkfifo $D/fifo$c
        $H/multimon/multimon-ng -q -t raw -a POCSAG512 -a POCSAG1200 -a POCSAG2400 -a FLEX -e -u -C DE $D/fifo$c > $D/wide$c.txt 2>&1 &
      done
      sleep 0.2; $D/wide $D/wa.cu8 250000 $D/wb.cu8 -150000 $D/fifoa $D/fifob $D/fifoc 2>/dev/null || { echo "   FAIL Breitband: Pegel oder verlorene Daten"; exit 1; }
      wait
      [ "$(grep -c "POCSAG1200: Address: 1234567 .*Breitband Kanal A 1200 Baud" $D/widea.txt)" = 2 ] && ! grep -q "Kanal B" $D/widea.txt || { echo "   FAIL Breitband Kanal A: $(cat $D/widea.txt)"; exit 1; }
      [ "$(grep -c "POCSAG2400: Address:  *654321 .*Breitband Kanal B 2400 Baud" $D/wideb.txt)" = 2 ] && ! grep -q "Kanal A" $D/wideb.txt || { echo "   FAIL Breitband Kanal B: $(cat $D/wideb.txt)"; exit 1; }
      [ ! -s $D/widec.txt ] || { echo "   FAIL Breitband: leerer Kanal dekodiert: $(cat $D/widec.txt)"; exit 1; }
      echo "   OK   Breitband: zwei Kanäle zugleich, je einmal vor und nach dem Versetzen der Stick-Mitte, leerer Kanal still" ;;
    selcall)
      host_tools
      D=$(stage selcall dsp.h dsp.cpp analog_rx.h pager_multi.h pager_multi.cpp spur_filter.h spur_filter.cpp analog_rx.cpp cw.cpp cw.h wfm_monitor.h signal_detector.h voice_out.h tone_squelch.h noise_reduction.h noise_reduction.cpp rs41.h rs41.cpp sonde_fsk.h sonde_fsk.cpp dfm.h dfm.cpp m10.h m10.cpp m20.h m20.cpp vdl2.h vdl2.cpp dmr.h dmr.cpp dpmr.h dpmr.cpp nxdn.h nxdn.cpp rds.h rds.cpp common.h fifo_writer.h fifo_writer.cpp)
      cp $T/dsp/audio_out.h $T/selcall/tap_multi.cpp $T/selcall/fifo_reopen.cpp $D/
      g++ -O2 -std=c++17 -I$D -o $D/fifo_reopen $D/fifo_reopen.cpp $D/fifo_writer.cpp -pthread
      $D/fifo_reopen $D
      g++ -O2 -std=c++17 -I$D -o $D/tap_multi $D/tap_multi.cpp $(rxlib plain -O2) -pthread
      python3 -I $T/selcall/check.py $H/multimon/multimon-ng $D/tap_multi $D ;;
  esac
  )
  rc=$?
  set -e
  [ $rc = 0 ] || { echo "================ $t: FAILED (exit $rc)"; FAILED="$FAILED $t"; }
done
[ -z "$FAILED" ] || { echo "================ FAILED:$FAILED"; exit 1; }

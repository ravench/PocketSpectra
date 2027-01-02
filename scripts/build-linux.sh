#!/bin/bash
# SPDX-License-Identifier: GPL-2.0-or-later
# Builds Pocket Spectra for Linux (Debian/Ubuntu/Raspberry Pi OS) on the machine it runs on and
# packs a .deb for its architecture (amd64 or arm64):
#   /opt/pocketspectra                 the application with its own Java runtime
#   /usr/lib/pocketspectra             native engine + decoders (rtl_433, dump1090, multimon-ng, meteor)
#   /usr/bin/pocketspectra             start command
#   /usr/lib/udev/rules.d/60-pocketspectra.rules     stick access for the logged-in user and plugdev
#   /etc/modprobe.d/pocketspectra-blacklist.conf keeps the DVB-T driver off the stick
#   /usr/share/doc/pocketspectra       copyright (every component with its licence), LICENSES/, notices/
# Needs: build-essential cmake pkg-config libpulse-dev openjdk-21-jdk (with jpackage), dpkg-dev
# (dpkg-shlibdeps and perl come with dpkg-dev)
# Output: build/linux/pocketspectra_<version>_<arch>.deb
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$ROOT/build/linux
LIB=$OUT/lib
ARCH=$(dpkg --print-architecture)
JOBS=$(getconf _NPROCESSORS_ONLN)
VERSION=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' "$ROOT/app/build.gradle.kts")
PREFIX_MAP="-ffile-prefix-map=$ROOT=."
rm -rf "$LIB" && mkdir -p "$LIB"

echo "== Engine ($ARCH)"
B=$OUT/native
cmake -S "$ROOT/desktop/native" -B "$B" -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_C_FLAGS="$PREFIX_MAP" -DCMAKE_CXX_FLAGS="$PREFIX_MAP" >/dev/null
cmake --build "$B" --target pocketspectra -j"$JOBS" >/dev/null
strip -o "$LIB/libpocketspectra.so" "$B/engine/libpocketspectra.so"

echo "== Decoder"
# shipped as lib<name>.so next to the engine, as on Android (the shared code starts them so)
tool() { strip -o "$LIB/lib$2.so" "$1"; echo "  lib$2.so"; }
# rtl_433 from a copy outside the repository: its CMake would otherwise stamp the app's git
# commit into the program
rm -rf "$OUT/rtl_433"  # its cache names the temporary source folder of the last run
SRC=$(mktemp -d); trap 'rm -rf "${SRC:?}"' EXIT; cp -r "$ROOT/third_party/rtl_433/." "$SRC/"
cmake -S "$SRC" -B "$OUT/rtl_433" -DCMAKE_BUILD_TYPE=Release -DENABLE_RTLSDR=OFF -DENABLE_SOAPYSDR=OFF \
  -DENABLE_OPENSSL=OFF -DBUILD_TESTING=OFF -DBUILD_DOCUMENTATION=OFF >/dev/null
cmake --build "$OUT/rtl_433" --target rtl_433 -j"$JOBS" >/dev/null
tool "$OUT/rtl_433/src/rtl_433" rtl_433
D=$OUT/dump1090; rm -rf "$D"; cp -r "$ROOT/third_party/dump1090" "$D"
make -C "$D" -j"$JOBS" dump1090 RTLSDR=no BLADERF=no HACKRF=no LIMESDR=no SOAPYSDR=no \
  DUMP1090_VERSION=pocketspectra CPPFLAGS="$PREFIX_MAP -I$ROOT/scripts/android_stubs" \
  DUMP1090_CFLAGS="-std=c11 -fno-common -w" LIBS_CURSES= >/dev/null
tool "$D/dump1090" dump1090
cmake -S "$ROOT/third_party/multimon-ng" -B "$OUT/multimon" -DCMAKE_BUILD_TYPE=Release -DX11_SUPPORT=OFF \
  -DPULSE_AUDIO_SUPPORT=OFF -DBUILD_TESTING=OFF >/dev/null
cmake --build "$OUT/multimon" --target multimon-ng -j"$JOBS" >/dev/null
tool "$OUT/multimon/multimon-ng" multimon
for T in meteor_demod meteor_decode; do
  cmake -S "$ROOT/third_party/$T" -B "$OUT/$T" -DCMAKE_BUILD_TYPE=Release -DENABLE_TUI=OFF -DUSE_PNG=OFF >/dev/null
  cmake --build "$OUT/$T" --target $T -j"$JOBS" >/dev/null
  tool "$OUT/$T/$T" $T
done

echo "== Anwendung"
(cd "$ROOT/desktop" && "$ROOT/gradlew" -p . --no-daemon -q -Pkotlin.compiler.execution.strategy=in-process createDistributable)
IMG=$ROOT/desktop/build/compose/binaries/main/app/pocketspectra
[ -x "$IMG/bin/pocketspectra" ] || { echo "Anwendung fehlt: $IMG"; exit 1; }

echo "== Paket"
P=$OUT/pkg; rm -rf "$P"
mkdir -p "$P/DEBIAN" "$P/opt" "$P/usr/lib" "$P/usr/bin" "$P/usr/share/applications" \
  "$P/usr/share/icons/hicolor/512x512/apps" "$P/usr/lib/udev/rules.d" "$P/etc/modprobe.d" "$P/usr/share/doc/pocketspectra"
cp -a "$IMG" "$P/opt/pocketspectra"
cp -a "$LIB" "$P/usr/lib/pocketspectra"
ln -s /opt/pocketspectra/bin/pocketspectra "$P/usr/bin/pocketspectra"
cp "$ROOT/desktop/src/main/resources/pocketspectra-icon.png" "$P/usr/share/icons/hicolor/512x512/apps/pocketspectra.png"
# the components of the package with their licences, as the app's licences screen lists them, the
# licence texts and the components' own notices; the Java runtime brings its own (lib/runtime/legal)
JDK=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")}
perl "$ROOT/scripts/linux-copyright.pl" "$ROOT" "$VERSION" "$P/opt/pocketspectra/lib/runtime/release" "$JDK/release" \
  > "$P/usr/share/doc/pocketspectra/copyright"
cp -r "$ROOT/LICENSES" "$ROOT/app/src/main/assets/notices" "$P/usr/share/doc/pocketspectra/"
cat > "$P/usr/share/applications/pocketspectra.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Pocket Spectra
GenericName=SDR Receiver
Comment=Radio, DAB+, ADS-B, 433 MHz and digital modes with an RTL-SDR stick
Exec=/opt/pocketspectra/bin/pocketspectra
Icon=pocketspectra
Terminal=false
Categories=AudioVideo;Audio;HamRadio;
Keywords=SDR;RTL-SDR;radio;DAB;ADS-B;
EOF
# the same stick list as on Android (res/xml/device_filter.xml, decimal IDs)
{
  echo "# Pocket Spectra: RTL-SDR sticks for the logged-in user (uaccess) and the group plugdev"
  sed -n 's/.*vendor-id="\([0-9]*\)" product-id="\([0-9]*\)".*/\1 \2/p' "$ROOT/app/src/main/res/xml/device_filter.xml" |
    while read -r v p; do
      printf 'SUBSYSTEM=="usb", ATTRS{idVendor}=="%04x", ATTRS{idProduct}=="%04x", MODE="0660", GROUP="plugdev", TAG+="uaccess", ENV{ID_SOFTWARE_RADIO}="1"\n' "$v" "$p"
    done
} > "$P/usr/lib/udev/rules.d/60-pocketspectra.rules"
cat > "$P/etc/modprobe.d/pocketspectra-blacklist.conf" <<EOF
# Pocket Spectra: the DVB-T driver would take the RTL-SDR stick
blacklist dvb_usb_rtl28xxu
blacklist rtl2832_sdr
blacklist rtl2832
blacklist r820t
EOF
cat > "$P/DEBIAN/postinst" <<'EOF'
#!/bin/sh
set -e
if [ "$1" = configure ]; then
  # free a plugged-in stick from the DVB-T driver now, not only after the next boot
  modprobe -r dvb_usb_rtl28xxu 2>/dev/null || true
  if command -v udevadm >/dev/null; then
    udevadm control --reload-rules 2>/dev/null || true
    udevadm trigger --subsystem-match=usb 2>/dev/null || true
  fi
  command -v update-desktop-database >/dev/null && update-desktop-database -q 2>/dev/null || true
fi
exit 0
EOF
cat > "$P/DEBIAN/postrm" <<'EOF'
#!/bin/sh
set -e
command -v udevadm >/dev/null && udevadm control --reload-rules 2>/dev/null || true
exit 0
EOF
chmod 755 "$P/DEBIAN/postinst" "$P/DEBIAN/postrm"
echo /etc/modprobe.d/pocketspectra-blacklist.conf > "$P/DEBIAN/conffiles"
SIZE=$(du -sk --apparent-size --exclude=DEBIAN "$P" | cut -f1)
# what the engine and the five programs are linked against, with the versions of this system
# (dpkg-shlibdeps wants a debian/control in its folder; an empty one does). The rest is what the
# Java runtime and Skiko open: sound, X11, fonts and OpenGL (libskiko links libGL.so.1: without
# libgl1 the window does not open on a system without a desktop's graphics libraries).
S=$OUT/shlibdeps; rm -rf "$S"; mkdir -p "$S/debian"; : > "$S/debian/control"
SHLIBS=$(cd "$S" && dpkg-shlibdeps -O "$LIB"/*.so | sed -n 's/^shlibs:Depends=//p')
[ -n "$SHLIBS" ] || { echo "dpkg-shlibdeps nennt keine Abhängigkeiten"; exit 1; }
cat > "$P/DEBIAN/control" <<EOF
Package: pocketspectra
Version: $VERSION
Architecture: $ARCH
Maintainer: Pocket Spectra <pocketspectra@users.noreply.github.com>
Installed-Size: $SIZE
Depends: $SHLIBS, libasound2 | libasound2t64, libx11-6, libxext6, libxrender1, libxtst6, libxi6, libfreetype6, libfontconfig1, libgl1
Recommends: pulseaudio | pipewire-pulse, avahi-utils, xdg-utils
Section: hamradio
Priority: optional
Homepage: https://github.com/Krypt0pr0xy/PocketSpectra
Description: SDR receiver for RTL-SDR sticks
 Radio (FM/AM/SSB/CW, DMR, dPMR, M17), DAB+, ADS-B aircraft on a map, 433 MHz
 sensors, pagers, SSTV, fax, RTTY, PSK31, Olivia, Hell, MFSK, DominoEX, Thor, MT63, NAVTEX, LoRa, weather satellites, AIS, ACARS, APRS and
 more with an RTL-SDR stick. The Linux edition of the Android app.
EOF
DEB=$OUT/pocketspectra_${VERSION}_$ARCH.deb
dpkg-deb --root-owner-group -Zxz --build "$P" "$DEB" >/dev/null
echo "  $DEB ($(du -h --apparent-size "$DEB" | cut -f1))"

# the same tree as a pacman package for Arch and its derivatives (CachyOS, EndeavourOS, Manjaro)
if command -v bsdtar >/dev/null && command -v zstd >/dev/null; then
  bash "$ROOT/scripts/pack-arch.sh" "$P" "$VERSION" "$ARCH" "$OUT"
else
  echo "  (kein Arch-Paket: bsdtar und zstd fehlen)"
fi

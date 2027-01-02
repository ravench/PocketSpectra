# libmpeg2 0.5.1

MPEG-1 and MPEG-2 video decoder by Aaron Holtzman, Michel Lespinasse and others
(http://libmpeg2.sourceforge.net/), from Debian's `mpeg2dec_0.5.1.orig.tar.gz`. Licence: GPL-2.0-or-later
(`COPYING`).

Only the portable C part of the library, unchanged: `libmpeg2/*.c`, `libmpeg2/*.h` and three headers of
`include/`. The MMX, AltiVec, VIS, Alpha and ARM routines, the player and the video outputs are left out.
`pocketspectra/config.h` is ours; it takes the place of the file made by `configure`.

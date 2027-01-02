# LDPC tables of DVB-S2 and DVB-T2

`dvb_s2_tables.hh` and `dvb_t2_tables.hh` from https://github.com/xdsopl/LDPC, commit
`32357d8ad55a6a302c34e093759f0454e45cca56`, unchanged. Copyright (C) 2018 Ahmet Inan, licence in
`LICENSE` (Zero-Clause BSD in its wording, plus the author's copyright line).

Only the parity bit address tables of the standards are used; the decoder is our own
(`app/src/main/cpp/dvb_fec.cpp`).

// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

/**
 * Who regulates gain "Automatisch" (a fixed value in dB overrides both): [APP] the app's slow
 * control ([AutoGain]), the default, or [STICK] the tuner's own AGC (librtlsdr's tuner gain mode 0,
 * as "Automatisch" did up to 1.15; on R820T/R828D the LNA and mixer regulate themselves).
 * On a stick the app's control regulated DAB+ and ADS-B clearly better, so it is the default.
 */
enum class GainMode {
    STICK, APP;

    companion object {
        /** The stored name; [APP] for anything else, also the former per-function "AUTO". */
        fun parse(name: String?): GainMode = entries.firstOrNull { it.name == name } ?: APP

        /** What runs in [mode]: without a tuner AGC ([stickAgc] false) always [APP]. */
        fun effective(mode: GainMode, stickAgc: Boolean = true): GainMode = if (!stickAgc) APP else mode

        /**
         * Whether the tuner named in the engine's device [info] ("…, Tuner R820T") has an AGC that
         * gain mode 0 switches on. In the bundled librtlsdr `fc0012_set_gain_mode` and
         * `fc2580_set_gain_mode` do nothing (librtlsdr.c), so the gain would stay where it was;
         * E4000 (`e4k_enable_manual_gain`), FC0013 (register 0x0d bit 3) and R820T/R828D
         * (`r82xx_set_gain`) switch their AGC. rtl_tcp servers run librtlsdr too: the same rule.
         */
        fun stickAgc(info: String): Boolean = !info.contains("Tuner FC0012") && !info.contains("Tuner FC2580")
    }
}

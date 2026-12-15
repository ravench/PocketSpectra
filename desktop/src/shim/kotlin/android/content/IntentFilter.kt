// SPDX-License-Identifier: GPL-2.0-or-later
package android.content

/** A filter for [Context.registerReceiver]; on Linux no broadcast is ever delivered. */
class IntentFilter(val action: String)

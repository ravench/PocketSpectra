// SPDX-License-Identifier: GPL-2.0-or-later
package androidx.activity.compose

import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

class ManagedActivityResultLauncher<I, O>(private val run: (I) -> Unit) {
    fun launch(input: I) = run(input)
}

/** Permissions are granted at once; "open a file" and "save as" show the desktop's file dialog. */
@Suppress("UNCHECKED_CAST")
@Composable
fun <I, O> rememberLauncherForActivityResult(contract: ActivityResultContract<I, O>, onResult: (O) -> Unit): ManagedActivityResultLauncher<I, O> {
    val cb = rememberUpdatedState(onResult)
    return remember(contract::class) {
        ManagedActivityResultLauncher { input: I ->
            when (contract) {
                is ActivityResultContracts.RequestPermission -> cb.value(true as O)
                is ActivityResultContracts.CreateDocument -> {
                    val d = FileDialog(null as Frame?, "", FileDialog.SAVE)
                    d.file = input as String
                    d.isVisible = true  // asks itself before it replaces a file
                    val f = d.file?.let { File(d.directory, it) }
                    cb.value((f?.let { android.net.Uri.fromFile(it) }) as O)
                }
                is ActivityResultContracts.OpenDocument -> {
                    val d = FileDialog(null as Frame?, "", FileDialog.LOAD)
                    val types = (input as Array<String>).toList()
                    val ext = types.mapNotNull { mimeExt[it] }
                    if (ext.isNotEmpty()) d.setFilenameFilter { _, name -> ext.any { name.lowercase().endsWith(it) } }
                    d.isVisible = true
                    val f = d.file?.let { File(d.directory, it) }
                    cb.value((f?.let { android.net.Uri.fromFile(it) }) as O)
                }
            }
        }
    }
}

private val mimeExt = mapOf("audio/wav" to ".wav", "audio/x-wav" to ".wav", "application/json" to ".json", "text/csv" to ".csv")

/** The desktop has no back button: the on-screen button does the same. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {}

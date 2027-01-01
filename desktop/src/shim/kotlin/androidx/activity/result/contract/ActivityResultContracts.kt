// SPDX-License-Identifier: GPL-2.0-or-later
package androidx.activity.result.contract

/** The contracts the app uses: a permission (always granted here), opening a file and choosing where to save one. */
sealed class ActivityResultContract<I, O>

object ActivityResultContracts {
    class RequestPermission : ActivityResultContract<String, Boolean>()
    class CreateDocument(val mimeType: String) : ActivityResultContract<String, android.net.Uri?>()
    class OpenDocument : ActivityResultContract<Array<String>, android.net.Uri?>()
}

package io.github.kamakazedan.plexampweb.debug

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.webkit.WebView

/**
 * Debug builds only (app/src/debug): the player's page can be inspected, from
 * chrome://inspect on a computer the phone's plugged into, as the downloads check
 * (.github/downloads-check) does. A provider, as Android starts those with the app,
 * before anything else. Release builds have none of it.
 */
class Inspectable : ContentProvider() {
    override fun onCreate(): Boolean {
        WebView.setWebContentsDebuggingEnabled(true)
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

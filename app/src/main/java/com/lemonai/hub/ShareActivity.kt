package com.lemonai.hub

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/**
 * Takes what other apps share with LimeAI to the one screen of the app. Without this step
 * the other app would get a second copy of that screen, and both would save the same chats.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_SUBJECT), intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct().let { if (it.size == 2 && it[0] in it[1]) it.drop(1) else it }.joinToString("\n")
        // Only files that the other app may give away itself, and none out of LimeAI.
        val files = files().filter { it.scheme == "content" && it.authority?.startsWith(packageName) != true }.take(MAX_FILES)
        val open = open(Intent(this, MainActivity::class.java)).putExtra(TEXT, text)
        if (files.isNotEmpty()) {
            open.clipData = ClipData.newRawUri("", files[0]).apply { files.drop(1).forEach { addItem(ClipData.Item(it)) } }
            // The files can only be read by a screen that got the right to it.
            open.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(open)
        finish()
    }

    @Suppress("DEPRECATION")
    private fun files(): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }

    companion object {
        const val TEXT = "shared_text"
        private const val MAX_FILES = 20

        /**
         * Makes [intent] open the screen that is there already. It looks like a tap on the icon of the app,
         * or a later tap on that icon would put a second copy of the screen on the first one.
         */
        fun open(intent: Intent): Intent = intent.setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

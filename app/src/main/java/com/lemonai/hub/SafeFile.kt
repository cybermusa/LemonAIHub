package com.lemonai.hub

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Text files that survive a full disk and a phone that turns off in the middle of writing. */
object SafeFile {
    private fun before(file: File) = File(file.path + ".bak")

    /** Writes beside the old file first. The old one stays as a copy. Returns false when nothing changed. */
    fun write(file: File, text: String): Boolean = try {
        file.parentFile?.mkdirs()
        val next = File(file.path + ".new")
        FileOutputStream(next).use {
            it.write(text.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        if (file.exists()) file.renameTo(before(file))
        next.renameTo(file)
    } catch (_: IOException) {
        false
    }

    /** Reads the file with [parse], or the copy from before when the file is broken or missing. */
    fun <T : Any> read(file: File, parse: (String) -> T): T? = listOf(file, before(file)).firstNotNullOfOrNull { f ->
        try {
            if (f.exists()) parse(f.readText(Charsets.UTF_8)) else null
        } catch (_: IOException) {
            null
        } catch (_: org.json.JSONException) {
            null
        }
    }

    fun exists(file: File) = file.exists() || before(file).exists()

    fun delete(file: File) {
        file.delete()
        before(file).delete()
    }
}

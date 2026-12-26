package ai.comma.auto.service

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Replaces the file only once all of [text] is on disk, so a crash or a full disk leaves the old one as it was. */
internal fun File.writeSafely(text: String) {
    absoluteFile.parentFile?.mkdirs()
    val temp = File("$path.tmp")
    try {
        FileOutputStream(temp).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        Files.move(temp.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE)
    } finally {
        temp.delete()
    }
}

/** A backup comes from outside, and one endless text would slow down every later save. */
internal fun JSONObject.shortText(key: String, fallback: String = ""): String = optString(key, fallback).take(500)

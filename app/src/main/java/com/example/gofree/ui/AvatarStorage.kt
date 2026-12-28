package com.example.gofree.ui

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

object AvatarStorage {
    private const val PREFS_NAME = "gofree_prefs"
    private const val KEY_AVATAR_PATH = "custom_avatar_path"
    private const val AVATAR_FILE_NAME = "custom_avatar.jpg"

    fun loadSavedAvatarUri(context: Context): Uri? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedPath = prefs.getString(KEY_AVATAR_PATH, null) ?: return null
        val file = File(savedPath)
        return if (file.exists() && file.length() > 0L) Uri.fromFile(file) else null
    }

    fun saveAvatarFromUri(context: Context, sourceUri: Uri): Uri? {
        return runCatching {
            val input = context.contentResolver.openInputStream(sourceUri) ?: return null
            val outFile = File(context.filesDir, AVATAR_FILE_NAME)
            val tempFile = File(context.filesDir, "$AVATAR_FILE_NAME.tmp")

            input.use { ins ->
                FileOutputStream(tempFile).use { outs ->
                    ins.copyTo(outs)
                }
            }

            if (outFile.exists()) {
                outFile.delete()
            }
            if (!tempFile.renameTo(outFile)) {
                tempFile.copyTo(outFile, overwrite = true)
                tempFile.delete()
            }

            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_AVATAR_PATH, outFile.absolutePath)
                .apply()

            Uri.fromFile(outFile)
        }.getOrNull()
    }

    fun clearSavedAvatar(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_AVATAR_PATH)
            .apply()

        val outFile = File(context.filesDir, AVATAR_FILE_NAME)
        if (outFile.exists()) {
            outFile.delete()
        }
        val tempFile = File(context.filesDir, "$AVATAR_FILE_NAME.tmp")
        if (tempFile.exists()) {
            tempFile.delete()
        }
    }
}
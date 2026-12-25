package com.example.gofree.speech

import android.content.Context
import android.media.MediaPlayer
import android.util.Log

class AudioFallbackPlayer(context: Context) {
    private val appContext = context.applicationContext
    private var mediaPlayer: MediaPlayer? = null

    fun playRawByName(resName: String): Boolean {
        val resId = appContext.resources.getIdentifier(resName, "raw", appContext.packageName)
        if (resId == 0) {
            Log.w("AudioFallbackPlayer", "Raw resource not found: $resName")
            return false
        }

        return try {
            release()
            mediaPlayer = MediaPlayer.create(appContext, resId)?.apply {
                setOnCompletionListener { release() }
                setOnErrorListener { _, _, _ ->
                    release()
                    true
                }
                start()
            }
            mediaPlayer != null
        } catch (e: Exception) {
            Log.e("AudioFallbackPlayer", "Failed to play raw resource: $resName", e)
            release()
            false
        }
    }

    fun release() {
        mediaPlayer?.runCatching {
            stop()
            release()
        }
        mediaPlayer = null
    }
}
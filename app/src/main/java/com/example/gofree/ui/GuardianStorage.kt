package com.example.gofree.ui

import android.content.Context
import com.example.gofree.data.RoutePlanner
import com.example.gofree.model.LatLngPoint
import kotlin.random.Random

data class GuardianTrackedLocation(
    val code: String,
    val label: String,
    val point: LatLngPoint,
    val updatedNote: String
)

object GuardianStorage {
    private const val PREFS_NAME = "gofree_guardian_prefs"
    private const val KEY_MY_CODE = "my_guardian_code"
    private const val KEY_SHARING_ENABLED = "sharing_enabled"
    private const val KEY_TRACKED_CODE = "tracked_guardian_code"

    fun loadOrCreateMyCode(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_MY_CODE, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = generateGuardianCode()
        prefs.edit().putString(KEY_MY_CODE, generated).apply()
        return generated
    }

    fun regenerateMyCode(context: Context): String {
        val generated = generateGuardianCode()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MY_CODE, generated)
            .apply()
        return generated
    }

    fun isSharingEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHARING_ENABLED, true)
    }

    fun setSharingEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHARING_ENABLED, enabled)
            .apply()
    }

    fun loadTrackedCode(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TRACKED_CODE, "")
            .orEmpty()
    }

    fun saveTrackedCode(context: Context, code: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TRACKED_CODE, code.trim().uppercase())
            .apply()
    }

    fun clearTrackedCode(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_TRACKED_CODE)
            .apply()
    }

    /**
     * 現時点のデモ用解決ロジック：
     * - 自分のコードと一致し、かつ共有OFFなら null（非公開）
     * - それ以外はコードに応じた愛心家園周辺の模擬座標を返す
     */
    fun resolveDemoLocation(
        context: Context,
        rawCode: String,
        currentUserPoint: LatLngPoint?
    ): GuardianTrackedLocation? {
        val normalized = rawCode.trim().uppercase()
        if (normalized.isEmpty()) return null

        val myCode = loadOrCreateMyCode(context)
        val sharingEnabled = isSharingEnabled(context)

        if (normalized == myCode && !sharingEnabled) {
            return null
        }

        val base = currentUserPoint ?: RoutePlanner.DEFAULT_START
        val hash = normalized.fold(0) { acc, ch -> (acc * 31 + ch.code) and 0x7fffffff }
        val latOffset = ((hash % 21) - 10) * 0.00012
        val lngOffset = (((hash / 21) % 21) - 10) * 0.00012

        val point = if (normalized == myCode && currentUserPoint != null) {
            currentUserPoint
        } else {
            LatLngPoint(
                lat = base.lat + latOffset,
                lng = base.lng + lngOffset
            )
        }

        return GuardianTrackedLocation(
            code = normalized,
            label = if (normalized == myCode) "本人守護定位" else "守護對象（$normalized）",
            point = point,
            updatedNote = "模擬即時定位・已授權代碼 $normalized"
        )
    }

    private fun generateGuardianCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val suffix = (1..4).map { chars[Random.nextInt(chars.length)] }.joinToString("")
        return "GF-$suffix"
    }
}
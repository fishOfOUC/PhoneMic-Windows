package com.phonemic.android.data

import android.content.Context
import com.phonemic.android.protocol.ConnectionTarget
import org.json.JSONArray
import org.json.JSONObject

data class SavedDevice(
    val id: String,
    val name: String,
    val rawUrl: String,
    val tofuPublicKeyB64: String? = null,
    val lastConnectedAt: Long = System.currentTimeMillis()
) {
    fun toTarget(): ConnectionTarget? = ConnectionTarget.parse(rawUrl)
}

/**
 * 极轻量本地持久化（SharedPreferences），零数据库初始化耗时。
 * 保存：历史已连接电脑列表、TOFU 公钥、上次连接目标与本地偏好。
 */
class DeviceStore(context: Context) {
    private val prefs = context.getSharedPreferences("phonemic_store_v1", Context.MODE_PRIVATE)

    fun loadDevices(): List<SavedDevice> {
        val raw = prefs.getString(KEY_DEVICES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        SavedDevice(
                            id = obj.getString("id"),
                            name = obj.optString("name", obj.getString("id")),
                            rawUrl = obj.getString("rawUrl"),
                            tofuPublicKeyB64 = obj.optString("tofuPk", "").ifEmpty { null },
                            lastConnectedAt = obj.optLong("lastAt", 0L)
                        )
                    )
                }
            }.sortedByDescending { it.lastConnectedAt }
        }.getOrDefault(emptyList())
    }

    fun getLastDevice(): SavedDevice? {
        val lastId = prefs.getString(KEY_LAST_DEVICE_ID, null)
        val devices = loadDevices()
        if (lastId != null) {
            devices.firstOrNull { it.id == lastId }?.let { return it }
        }
        return devices.firstOrNull()
    }

    fun upsertDevice(target: ConnectionTarget, tofuPublicKeyB64: String? = null): List<SavedDevice> {
        val existing = loadDevices().toMutableList()
        val idx = existing.indexOfFirst { it.id == target.id }
        val prev = if (idx >= 0) existing[idx] else null
        val updated = SavedDevice(
            id = target.id,
            name = prev?.name?.takeIf { it.isNotBlank() && it != target.id } ?: target.displayName,
            rawUrl = target.rawUrl,
            tofuPublicKeyB64 = tofuPublicKeyB64 ?: prev?.tofuPublicKeyB64,
            lastConnectedAt = System.currentTimeMillis()
        )
        if (idx >= 0) existing[idx] = updated else existing.add(0, updated)
        val trimmed = existing.sortedByDescending { it.lastConnectedAt }.take(12)
        saveDevices(trimmed)
        prefs.edit().putString(KEY_LAST_DEVICE_ID, target.id).apply()
        return trimmed
    }

    fun updateTofuKey(deviceId: String, pkB64: String?) {
        val list = loadDevices().map {
            if (it.id == deviceId) it.copy(tofuPublicKeyB64 = pkB64) else it
        }
        saveDevices(list)
    }

    fun getTofuKey(deviceId: String): String? =
        loadDevices().firstOrNull { it.id == deviceId }?.tofuPublicKeyB64

    fun removeDevice(deviceId: String): List<SavedDevice> {
        val next = loadDevices().filterNot { it.id == deviceId }
        saveDevices(next)
        if (prefs.getString(KEY_LAST_DEVICE_ID, null) == deviceId) {
            prefs.edit().putString(KEY_LAST_DEVICE_ID, next.firstOrNull()?.id).apply()
        }
        return next
    }

    fun getLocalAutoSend(): Boolean = prefs.getBoolean(KEY_AUTO_SEND, true)

    fun setLocalAutoSend(auto: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SEND, auto).apply()
    }

    private fun saveDevices(devices: List<SavedDevice>) {
        val arr = JSONArray()
        for (d in devices) {
            arr.put(
                JSONObject().apply {
                    put("id", d.id)
                    put("name", d.name)
                    put("rawUrl", d.rawUrl)
                    if (!d.tofuPublicKeyB64.isNullOrBlank()) put("tofuPk", d.tofuPublicKeyB64)
                    put("lastAt", d.lastConnectedAt)
                }
            )
        }
        prefs.edit().putString(KEY_DEVICES, arr.toString()).apply()
    }

    companion object {
        private const val KEY_DEVICES = "devices_json"
        private const val KEY_LAST_DEVICE_ID = "last_device_id"
        private const val KEY_AUTO_SEND = "auto_send"
    }
}

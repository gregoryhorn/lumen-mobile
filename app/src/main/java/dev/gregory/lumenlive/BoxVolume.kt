package dev.gregory.lumenlive

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.util.Log

/** Run once on entry, before playback: ohm redirects volume during Dolby passthrough. */
internal fun restoreBoxVolume(context: Context) {
    if (Build.DEVICE != "ohm") return
    try {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val stream = AudioManager.STREAM_MUSIC
        val max = audio.getStreamMaxVolume(stream)
        if (audio.isVolumeFixed || audio.getStreamVolume(stream) >= max) return
        if (Settings.Global.getInt(context.contentResolver, "hdmi_control_enabled", -1) != 0) return
        val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        if (AudioDeviceInfo.TYPE_HDMI !in outputs || outputs.any {
                it != AudioDeviceInfo.TYPE_HDMI && it != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }) return
        if (audio.isMusicActive) return
        audio.setStreamVolume(stream, max, 0)
        if (audio.getStreamVolume(stream) != max) Log.w("BoxVolume", "HDMI level unchanged")
    } catch (_: SecurityException) {
        Log.w("BoxVolume", "Device restricted HDMI volume control")
    }
}

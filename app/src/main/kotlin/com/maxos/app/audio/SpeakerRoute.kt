package com.maxos.app.audio

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Call audio plays through the quiet earpiece by default. This sends it to the loudspeaker, or to
 * a headset when one is connected, and follows devices as they come and go.
 */
class SpeakerRoute(private val am: AudioManager) {
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = apply()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = apply()
    }

    fun start() {
        apply()
        am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    }

    fun stop() {
        am.unregisterAudioDeviceCallback(callback)
        if (Build.VERSION.SDK_INT >= 31) {
            am.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = false
        }
    }

    private fun apply() {
        if (Build.VERSION.SDK_INT >= 31) {
            val devices = am.availableCommunicationDevices
            val type = preferredOutput(devices.map { it.type })
            devices.firstOrNull { it.type == type }?.let(am::setCommunicationDevice)
        } else {
            val types = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = preferredOutput(types) == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
    }
}

private val HEADSETS = listOf(
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_HEARING_AID
)

/** A connected headset wins; otherwise the loudspeaker, never the earpiece. */
fun preferredOutput(available: List<Int>): Int = HEADSETS.firstOrNull { it in available } ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

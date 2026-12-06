package tv.matchday.camera

import android.content.Context
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import com.pedro.encoder.input.sources.audio.MicrophoneSource

/** Mute button and the choice of microphone on the phone camera / Chameleon screen. Part of [MainActivity]. */
internal class SoundPanel(private val a: MainActivity) {
    private val prefs get() = a.prefs
    private fun toast(msg: String) = a.toast(msg)

    private lateinit var btnMute: Button
    private lateinit var microphone: Spinner
    /** Sound off: the stream and the recording carry silence. Never saved: a new start has sound. */
    private var muted = false
    private var mics: List<Mics.Mic> = emptyList()
    private var micCallback: android.media.AudioDeviceCallback? = null

    fun setup() {
        btnMute = a.findViewById(R.id.btnMute)
        microphone = a.findViewById(R.id.microphone)
        btnMute.setOnClickListener {
            muted = !muted
            applySound()
            toast(if (muted) "Sound off: viewers and the recording get silence" else "Sound on")
        }
        microphone.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val key = mics.getOrNull(pos)?.key ?: return
                // Only a choice by hand is saved: the list also falls back to "Automatic" by
                // itself while the saved microphone is unplugged, and that must not erase it.
                if (key == Mics.choose(prefs.getString("mic", Mics.DEFAULT), mics)) return
                prefs.edit().putString("mic", key).apply()
                applySound()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        refreshMics()
        // A microphone plugged in or pulled out in the middle of a stream.
        micCallback = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) { refreshMics(); applySound() }
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) { refreshMics(); applySound() }
        }.also { (a.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).registerAudioDeviceCallback(it, null) }
    }

    private fun refreshMics() {
        mics = Mics.available(a)
        microphone.adapter = ArrayAdapter(a, R.layout.spinner_item, mics.map { it.label }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        val chosen = Mics.choose(prefs.getString("mic", Mics.DEFAULT), mics)
        microphone.setSelection(mics.indexOfFirst { it.key == chosen }.coerceAtLeast(0))
    }

    /** Puts the mute state and the chosen microphone onto the running audio input, and shows them. */
    fun applySound() {
        (a.stream?.audioSource as? MicrophoneSource)?.let { mic ->
            if (muted) mic.mute() else mic.unMute()
            val chosen = Mics.choose(prefs.getString("mic", Mics.DEFAULT), mics)
            // null = Android's own choice again
            runCatching { mic.setPreferredDevice(Mics.device(a, chosen)) }
        }
        btnMute.text = if (muted) "Sound OFF" else "Mute"
        a.tint(btnMute, if (muted) 0xFFC62828.toInt() else null)
        a.liveBadge.text = if (muted) "● SENDING · NO SOUND" else "● SENDING"
    }

    fun release() {
        micCallback?.let { (a.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).unregisterAudioDeviceCallback(it) }
    }
}

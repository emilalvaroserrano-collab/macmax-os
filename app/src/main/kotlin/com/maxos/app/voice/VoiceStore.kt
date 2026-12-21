package com.maxos.app.voice

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

private val Context.voiceData by preferencesDataStore("voice")

/** The voice the user picked. A running session keeps the voice it started with. */
class VoiceStore(private val data: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.voiceData)

    val selected: Flow<Voice> = data.data.map { Voice.named(it[KEY]) }.distinctUntilChanged()

    /** Who the user is talking to: the session's voice, or the selected one between sessions. */
    val current: Flow<Voice> = combine(selected, inSession) { s, live -> live ?: s }.distinctUntilChanged()

    suspend fun select(voice: Voice) {
        data.edit { it[KEY] = voice.name }
    }

    /** One small local read, for places that can't wait. */
    fun selectedNow(): Voice = runBlocking { selected.first() }
    fun currentNow(): Voice = inSession.value ?: selectedNow()

    companion object {
        private val KEY = stringPreferencesKey("voice")

        /** Set while a session runs. */
        val inSession = MutableStateFlow<Voice?>(null)
    }
}

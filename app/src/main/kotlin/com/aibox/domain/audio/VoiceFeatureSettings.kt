package com.aibox.domain.audio

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.voiceFeatureDataStore by preferencesDataStore("voice_features")

/**
 * App 语音通道入口开关（系统语音识别 + 系统 TTS 朗读）。
 *
 * 默认开启（保持历史行为）；供应商预设页「语音输入与朗读（App 语音通道）」开关真实写入这里，
 * 聊天页据此控制麦克风按钮与消息「朗读」入口是否可用。
 */
class VoiceFeatureSettings(private val context: Context) {

    private val inputKey = booleanPreferencesKey("voice_input_enabled")
    private val readKey = booleanPreferencesKey("tts_read_enabled")

    val voiceInputEnabled: Flow<Boolean> = context.voiceFeatureDataStore.data.map { it[inputKey] ?: true }
    val ttsReadEnabled: Flow<Boolean> = context.voiceFeatureDataStore.data.map { it[readKey] ?: true }

    suspend fun setVoiceInputEnabled(enabled: Boolean) {
        context.voiceFeatureDataStore.edit { it[inputKey] = enabled }
    }

    suspend fun setTtsReadEnabled(enabled: Boolean) {
        context.voiceFeatureDataStore.edit { it[readKey] = enabled }
    }
}

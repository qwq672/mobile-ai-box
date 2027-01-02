package com.aibox.ui.textaction

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import com.aibox.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

data class ExternalTextRequest(val action: String, val text: String)

/** 系统「文本选择菜单」点入后跨 Activity 传递的一次性动作。 */
object ExternalTextBridge {
    private val _pending = MutableStateFlow<ExternalTextRequest?>(null)
    val pending: StateFlow<ExternalTextRequest?> = _pending
    fun post(action: String, text: String) { _pending.value = ExternalTextRequest(action, text) }
    fun consume() { _pending.value = null }
}

/** 把「提问 / 翻译」两个开关同步到系统文本选择菜单的两个 activity-alias 启用状态。 */
object TextActionSync {
    private const val ASK_ALIAS = "com.aibox.ui.textaction.ProcessTextAskAlias"
    private const val TRANSLATE_ALIAS = "com.aibox.ui.textaction.ProcessTextTranslateAlias"

    fun apply(context: Context, ask: Boolean, translate: Boolean) {
        val pm = context.packageManager
        runCatching {
            pm.setComponentEnabledSetting(
                ComponentName(context.packageName, ASK_ALIAS),
                if (ask) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
        runCatching {
            pm.setComponentEnabledSetting(
                ComponentName(context.packageName, TRANSLATE_ALIAS),
                if (translate) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }

    private var started = false
    fun startObserving(context: Context) {
        synchronized(this) {
            if (started) return
            started = true
            val app = context.applicationContext
            val settings = com.aibox.AIBoxApp.instance.container.settingsRepository
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                settings.textSelectAsk.combine(settings.textSelectTranslate) { a, t -> a to t }.collect { (a, t) ->
                    apply(app, a, t)
                }
            }
        }
    }
}

/**
 * 系统文本选择菜单（android.intent.action.PROCESS_TEXT）入口。
 * 通过两个 activity-alias 分别以「通过 AIBox 提问」「通过 AIBox 翻译」出现在系统选词菜单中，支持独立开关。
 */
class ProcessTextActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim().orEmpty()
        var action = intent?.getStringExtra("aibox_text_action")
        if (action.isNullOrBlank()) {
            runCatching {
                val comp = intent?.component
                val info = if (comp != null) packageManager.getActivityInfo(comp, PackageManager.GET_META_DATA)
                           else packageManager.getActivityInfo(ComponentName(this, componentName.className), PackageManager.GET_META_DATA)
                action = info.metaData?.getString("aibox_text_action")
            }
        }
        if (action.isNullOrBlank()) {
            action = if (intent?.component?.className?.contains("Translate", ignoreCase = true) == true) "translate" else "ask"
        }
        if (text.isNotEmpty()) {
            ExternalTextBridge.post(action, text)
        }
        val launch = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(launch) }
        overridePendingTransition(0, 0)
        finish()
    }
}

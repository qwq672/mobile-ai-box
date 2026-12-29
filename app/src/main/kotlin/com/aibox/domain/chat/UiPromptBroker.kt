package com.aibox.domain.chat

import com.aibox.domain.tool.UserChoiceAnswer
import com.aibox.domain.tool.UserChoiceRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 跨会话工具确认 / 提问弹窗 Broker。
 *
 * 解决两个后台推理隐患：
 * - 旧路径 Deferred 挂在某个 ViewModel 的 TVM 上，切走/销毁后永远挂起；
 * - 后台会话 A 的工具确认弹到正在看会话 B 的界面上。
 *
 * 规则：用户当前正在看发起会话（或不在任何聊天会话页内）时立即弹出；
 * 用户正在别的会话聊天页内时先静默挂起，会话列表显示「待确认」标记，切过去后自动弹出。
 * Deferred 由本 Broker 持有，协程取消时 finally 清理，绝不遗留悬挂。
 */
class UiPromptBroker {

    data class ConfirmPrompt(
        val id: Long,
        val sessionId: Long,
        val sessionTitle: String,
        val promptText: String,
        val params: Map<String, Any>,
        val deferred: CompletableDeferred<Boolean>
    )

    data class ChoicePrompt(
        val id: Long,
        val sessionId: Long,
        val sessionTitle: String,
        val request: UserChoiceRequest,
        val deferred: CompletableDeferred<UserChoiceAnswer?>
    )

    private val lock = Any()
    private val pendingConfirms = ArrayDeque<ConfirmPrompt>()
    private val pendingChoices = ArrayDeque<ChoicePrompt>()

    private val _activeConfirm = MutableStateFlow<ConfirmPrompt?>(null)
    val activeConfirm: StateFlow<ConfirmPrompt?> = _activeConfirm.asStateFlow()

    private val _activeChoice = MutableStateFlow<ChoicePrompt?>(null)
    val activeChoice: StateFlow<ChoicePrompt?> = _activeChoice.asStateFlow()

    @Volatile var foregroundChatVisible: Boolean = false
        private set
    @Volatile var foregroundSessionId: Long = -1L
        private set

    var onDirty: () -> Unit = {}
    var titleProvider: (suspend (Long) -> String)? = null

    fun setForeground(visible: Boolean, sid: Long) {
        foregroundChatVisible = visible
        foregroundSessionId = sid
        promoteNext()
    }

    fun hasPendingFor(sessionId: Long): Boolean {
        synchronized(lock) {
            if (pendingConfirms.any { it.sessionId == sessionId } || pendingChoices.any { it.sessionId == sessionId }) {
                return true
            }
        }
        return _activeConfirm.value?.sessionId == sessionId || _activeChoice.value?.sessionId == sessionId
    }

    private suspend fun sessionTitleOf(sessionId: Long): String {
        if (sessionId <= 0L) return ""
        return runCatching { titleProvider?.invoke(sessionId).orEmpty() }.getOrDefault("")
    }

    suspend fun requestConfirm(sessionId: Long, promptText: String, params: Map<String, Any>): Boolean {
        val p = ConfirmPrompt(
            id = System.nanoTime(),
            sessionId = sessionId,
            sessionTitle = sessionTitleOf(sessionId),
            promptText = promptText.ifBlank { "确认执行此工具？" },
            params = params,
            deferred = CompletableDeferred()
        )
        synchronized(lock) { pendingConfirms.addLast(p) }
        onDirty()
        promoteNext()
        return try {
            p.deferred.await()
        } finally {
            synchronized(lock) { pendingConfirms.remove(p) }
            if (_activeConfirm.value === p) _activeConfirm.value = null
            onDirty()
            promoteNext()
        }
    }

    suspend fun requestChoice(sessionId: Long, request: UserChoiceRequest): UserChoiceAnswer? {
        val p = ChoicePrompt(
            id = System.nanoTime(),
            sessionId = sessionId,
            sessionTitle = sessionTitleOf(sessionId),
            request = request,
            deferred = CompletableDeferred()
        )
        synchronized(lock) { pendingChoices.addLast(p) }
        onDirty()
        promoteNext()
        return try {
            p.deferred.await()
        } finally {
            synchronized(lock) { pendingChoices.remove(p) }
            if (_activeChoice.value === p) _activeChoice.value = null
            onDirty()
            promoteNext()
        }
    }

    private fun shouldShowNow(sessionId: Long): Boolean {
        // 用户不在某个具体聊天会话里（例如在历史列表、设置页）→ 可直接弹出全局面板并标明会话名；
        // 正在另一个会话聊天页内 → 不插队打扰，等切过去再弹。
        return !foregroundChatVisible || sessionId == foregroundSessionId
    }

    @Synchronized
    private fun promoteNext() {
        if (_activeConfirm.value != null || _activeChoice.value != null) return
        synchronized(lock) {
            val ci = pendingConfirms.indexOfFirst { shouldShowNow(it.sessionId) }
            if (ci >= 0) {
                val p = pendingConfirms.removeAt(ci)
                _activeConfirm.value = p
                onDirty()
                return
            }
            val chi = pendingChoices.indexOfFirst { shouldShowNow(it.sessionId) }
            if (chi >= 0) {
                val p = pendingChoices.removeAt(chi)
                _activeChoice.value = p
                onDirty()
            }
        }
    }

    fun resolveConfirm(approved: Boolean) {
        val p = _activeConfirm.value ?: return
        _activeConfirm.value = null
        if (!p.deferred.isCompleted) p.deferred.complete(approved)
        onDirty()
        promoteNext()
    }

    fun resolveChoice(ans: UserChoiceAnswer?) {
        val p = _activeChoice.value ?: return
        _activeChoice.value = null
        if (!p.deferred.isCompleted) p.deferred.complete(ans)
        onDirty()
        promoteNext()
    }
}

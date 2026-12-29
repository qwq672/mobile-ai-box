package com.aibox.domain.chat

import android.content.Context
import com.aibox.data.model.MsgPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 一次归属到具体会话的推理回合（从 ChatViewModel 单变量提升到容器级协调器）。
 */
class LiveGeneration(
    val sid: Long,
    val isCloud: Boolean,
    val runId: Long,
    val startedAtMs: Long,
    val sessionTitle: String = ""
) {
    @Volatile var currentStream: String = ""
    @Volatile var streamParts: List<MsgPart> = emptyList()
    @Volatile var cancelRequested: Boolean = false
    @Volatile var job: Job? = null
    /** running（占槽执行中）/ queued（排队等槽位）。 */
    @Volatile var state: String = "running"
    @Volatile var holdsLocalSlot: Boolean = false
    @Volatile var holdsCloudSlot: Boolean = false
    val interjections = java.util.concurrent.ConcurrentLinkedQueue<String>()
}

/**
 * 容器级会话推理协调器：
 * - 按 sessionId 保存所有活动/排队中的回合，切会话或 ViewModel 重建都不丢引用；
 * - 本地模型严格单槽（Mutex 串行队列，跨会话排队执行，杜绝多模型并发抢 NPU/内存）；
 * - 云端模型按会话并行（默认最多 3 个并发）；
 * - 精确按 sessionId 停止：仅当目标回合持有本地槽位时才打断 native 引擎；
 * - 维护会话列表状态徽标（running / queued / confirm）与跨启动持久化的未读标记。
 */
class ChatRunCoordinator(
    appContext: Context,
    private val localInterrupt: () -> Unit,
    private val promptBroker: UiPromptBroker
) {
    private val runs = ConcurrentHashMap<Long, LiveGeneration>()
    private val localMutex = Mutex()
    private val cloudLock = Any()
    private val cloudActive = AtomicInteger(0)

    private val _badges = MutableStateFlow<Map<Long, String>>(emptyMap())
    val badges: StateFlow<Map<Long, String>> = _badges.asStateFlow()

    private val unreadPrefs = appContext.getSharedPreferences("aibox_session_unread", Context.MODE_PRIVATE)
    private val _unreadIds = MutableStateFlow<Set<Long>>(readUnreadSet())
    val unreadIds: StateFlow<Set<Long>> = _unreadIds.asStateFlow()

    val draftRecoveryDone = AtomicBoolean(false)

    init {
        promptBroker.onDirty = { refreshBadges() }
    }

    private fun readUnreadSet(): Set<Long> {
        return unreadPrefs.getStringSet("unread_ids", emptySet())
            ?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
    }

    private fun persistUnread(set: Set<Long>) {
        unreadPrefs.edit().putStringSet("unread_ids", set.map { it.toString() }.toSet()).apply()
    }

    @Synchronized
    fun markUnread(sid: Long) {
        if (sid <= 0L) return
        if (sid in _unreadIds.value) return
        val next = _unreadIds.value + sid
        _unreadIds.value = next
        persistUnread(next)
    }

    @Synchronized
    fun markRead(sid: Long) {
        if (sid !in _unreadIds.value) return
        val next = _unreadIds.value - sid
        _unreadIds.value = next
        persistUnread(next)
    }

    fun get(sid: Long): LiveGeneration? = runs[sid]

    fun snapshotRuns(): Map<Long, LiveGeneration> = runs.toMap()

    fun startRun(sid: Long, isCloud: Boolean, title: String): LiveGeneration {
        val run = LiveGeneration(
            sid = sid,
            isCloud = isCloud,
            runId = System.nanoTime(),
            startedAtMs = System.currentTimeMillis(),
            sessionTitle = title
        )
        runs[sid] = run
        refreshBadges()
        return run
    }

    /** 原子比较移除：旧回合退出不会误删同会话后起的新回合。 */
    fun removeRun(run: LiveGeneration): Boolean {
        val removed = runs.remove(run.sid, run)
        if (removed) {
            releaseSlotIfHeld(run)
            refreshBadges()
        }
        return removed
    }

    fun refreshBadges() {
        val next = HashMap<Long, String>()
        for ((sid, r) in runs) {
            next[sid] = when {
                promptBroker.hasPendingFor(sid) -> "confirm"
                r.state == "queued" -> "queued"
                else -> "running"
            }
        }
        _badges.value = next
    }

    /**
     * 获取本回合的执行槽位。本地模型进入单槽 Mutex 排队（state 置 queued），
     * 云端模型等待并发计数低于上限。返回 false 表示排队期间已被取消，调用方应直接收尾不推理。
     */
    suspend fun awaitTurnSlot(run: LiveGeneration): Boolean {
        if (run.cancelRequested || !currentCoroutineContext().isActive) return false
        if (run.isCloud) {
            run.state = "queued"
            refreshBadges()
            while (currentCoroutineContext().isActive && !run.cancelRequested) {
                var acquired = false
                synchronized(cloudLock) {
                    if (cloudActive.get() < MAX_CLOUD_PARALLEL) {
                        cloudActive.incrementAndGet()
                        run.holdsCloudSlot = true
                        acquired = true
                    }
                }
                if (acquired) break
                delay(350)
            }
            if (!run.holdsCloudSlot) return false
            run.state = "running"
            refreshBadges()
            return true
        }

        run.state = "queued"
        refreshBadges()
        try {
            localMutex.lock()
        } catch (ce: CancellationException) {
            return false
        }
        if (run.cancelRequested || !currentCoroutineContext().isActive) {
            localMutex.unlock()
            return false
        }
        run.holdsLocalSlot = true
        run.state = "running"
        refreshBadges()
        return true
    }

    fun releaseSlotIfHeld(run: LiveGeneration) {
        synchronized(run) {
            if (run.holdsLocalSlot) {
                run.holdsLocalSlot = false
                runCatching { localMutex.unlock() }
            }
            if (run.holdsCloudSlot) {
                run.holdsCloudSlot = false
                synchronized(cloudLock) { cloudActive.decrementAndGet() }
            }
        }
    }

    /** 精确停止指定会话的后台回合；只有本地占槽回合才打断 native 引擎。 */
    fun requestStop(sid: Long): Boolean {
        val run = runs[sid] ?: return false
        run.cancelRequested = true
        if (run.holdsLocalSlot) {
            runCatching { localInterrupt() }
        }
        run.job?.cancel()
        refreshBadges()
        return true
    }

    init {
        promptBroker.onDirty = { refreshBadges() }
    }

    companion object {
        const val MAX_CLOUD_PARALLEL = 3
    }
}

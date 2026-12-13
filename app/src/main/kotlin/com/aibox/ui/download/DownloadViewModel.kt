package com.aibox.ui.download

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aibox.AIBoxApp
import com.aibox.data.repo.SettingsRepository
import com.aibox.domain.download.DownloadPausedException
import com.aibox.domain.download.ModelSource
import com.aibox.domain.download.RemoteGgufFile
import com.aibox.domain.download.RemoteModelSummary
import com.aibox.util.FileUtils
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File

class DownloadViewModel : ViewModel() {

    private val container get() = AIBoxApp.instance.container
    private val settings: SettingsRepository get() = container.settingsRepository

    enum class TaskState { IDLE, RUNNING, PAUSED, DONE, FAILED }

    /** 单个下载任务的状态（UI 行内展示）。 */
    data class DownloadTask(
        val state: TaskState = TaskState.IDLE,
        val percent: Int = 0,
        val downloaded: Long = 0,
        val total: Long = -1,
        val speed: Long = 0
    )

    data class UiState(
        val sources: List<ModelSource> = emptyList(),
        val currentSourceId: String = "hf_mirror",
        val repoInput: String = "",
        val files: List<RemoteGgufFile> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
        /** 每文件下载状态，key = 仓库内路径 */
        val tasks: Map<String, DownloadTask> = emptyMap(),
        /** HF-Mirror.com 下载失败时是否自动改用 hf-mirror.net */
        val hfMirrorFallback: Boolean = true,
        // ===== 搜索 =====
        val searchQuery: String = "",
        val searchResults: List<RemoteModelSummary> = emptyList(),
        val searching: Boolean = false,
        /** 当前展开文件列表的仓库（空 = 还在搜索结果页） */
        val activeRepo: String = "",
        /** 当前下载源是否支持关键词搜索 */
        val searchSupported: Boolean = true,
        /**
         * 列文件失败时的错误（与通用 error 分开）：失败时 files 也为空，
         * 若共用 error + "没找到"会把 400/超时误报成"仓库里没有 gguf"。
         * 非空时 UI 显示内联错误卡片 + 重试，而不是"没找到"。
         */
        val listError: String? = null
    )

    /** 一键推荐模型 */
    data class PrefabModel(
        val label: String,
        val repo: String,
        val file: String,
        val note: String
    )

    val prefabs = listOf(
        PrefabModel("Qwen2.5-1.5B-Instruct · Q6_K",
            "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
            "qwen2.5-1.5b-instruct-q6_k.gguf",
            "约 1.2 GB · 均衡推荐"),
        PrefabModel("Gemma-3-1B-IT · Q8_0",
            "google/gemma-3-1b-it-GGUF",
            "gemma-3-1b-it-Q8_0.gguf",
            "约 1.1 GB · 小而快"),
        PrefabModel("Qwen2.5-3B-Instruct · Q4_K_M",
            "Qwen/Qwen2.5-3B-Instruct-GGUF",
            "qwen2.5-3b-instruct-q4_k_m.gguf",
            "约 2.0 GB · 更强能力"),
        PrefabModel("LFM2.6B · Q4_K_M",
            "LiquidAI/LFM2.6B-Instruct-GGUF",
            "lfm2.6b-instruct-q4_k_m.gguf",
            "约 1.6 GB · 流式小模型")
    )

    private val _ui = MutableStateFlow(UiState(sources = container.downloadSources))
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    /**
     * 每个 key 的会话号：暂停 / 停止 / 重新开始都会递增，
     * 旧协程回来时发现会话号变了就不再改状态（避免“暂停后又被写成失败”）。
     */
    private val sessions = mutableMapOf<String, Int>()

    init {
        viewModelScope.launch {
            settings.downloadSource.collectLatest { src ->
                _ui.value = _ui.value.copy(
                    currentSourceId = src,
                    // 魔搭没有公开的模型搜索接口，只能按仓库 ID 下载
                    searchSupported = src != "modelscope"
                )
            }
        }
        viewModelScope.launch {
            settings.hfMirrorFallback.collectLatest { on ->
                _ui.value = _ui.value.copy(hfMirrorFallback = on)
            }
        }
    }

    fun selectSource(id: String) {
        viewModelScope.launch { settings.setDownloadSource(id) }
        _ui.value = _ui.value.copy(searchResults = emptyList(), files = emptyList(), activeRepo = "", listError = null)
    }

    /** HF-Mirror.com 失败时是否回退到 hf-mirror.net。 */
    fun setHfMirrorFallback(on: Boolean) {
        viewModelScope.launch { settings.setHfMirrorFallback(on) }
    }

    fun onRepoInput(v: String) { _ui.value = _ui.value.copy(repoInput = v) }

    // ==================== 下载状态 ====================

    private fun destOf(path: String): File =
        File(FileUtils.modelsDir(container.appContext), path.substringAfterLast('/'))

    private fun nextSession(key: String): Int {
        val s = (sessions[key] ?: 0) + 1
        sessions[key] = s
        return s
    }

    private fun isCurrent(key: String, session: Int) = sessions[key] == session

    private fun setTask(key: String, session: Int, transform: (DownloadTask) -> DownloadTask) {
        if (!isCurrent(key, session)) return
        val cur = _ui.value.tasks[key] ?: DownloadTask()
        _ui.value = _ui.value.copy(tasks = _ui.value.tasks + (key to transform(cur)))
    }

    private fun taskOf(key: String): DownloadTask =
        _ui.value.tasks[key] ?: DownloadTask()

    /** 暂停：中断请求，保留已下载的临时文件。 */
    fun pauseDownload(file: RemoteGgufFile) {
        val key = file.path
        val session = nextSession(key)
        container.downloadManager.pause(destOf(key))
        setTask(key, session) { it.copy(state = TaskState.PAUSED, speed = 0) }
    }

    /** 停止：中断请求并删除残留文件。 */
    fun stopDownload(file: RemoteGgufFile) {
        val key = file.path
        val session = nextSession(key)
        val dest = destOf(key)
        container.downloadManager.cancel(dest)
        runCatching { if (dest.exists()) dest.delete() }
        setTask(key, session) { DownloadTask() }
    }

    fun pausePrefab(p: PrefabModel) = pauseDownload(
        RemoteGgufFile(path = p.file, sizeBytes = 0, lastModified = "")
    )

    fun stopPrefab(p: PrefabModel) = stopDownload(
        RemoteGgufFile(path = p.file, sizeBytes = 0, lastModified = "")
    )

    // ==================== 搜索 ====================

    fun onSearchQuery(v: String) { _ui.value = _ui.value.copy(searchQuery = v) }

    fun search() {
        val q = _ui.value.searchQuery.trim()
        if (q.isEmpty()) return
        if (!_ui.value.searchSupported) {
            _ui.value = _ui.value.copy(error = "魔搭暂不支持关键词搜索，请直接输入仓库 ID 后下载")
            return
        }
        viewModelScope.launch {
            _ui.value = _ui.value.copy(searching = true, error = null, searchResults = emptyList(), activeRepo = "")
            LogSystem.info("aibox.ui.download", "DownloadVM: search '$q' on ${_ui.value.currentSourceId}")
            runCatching {
                container.sourceById(_ui.value.currentSourceId).searchModels(q)
            }.onSuccess { list ->
                _ui.value = _ui.value.copy(searching = false, searchResults = list)
            }.onFailure { e ->
                _ui.value = _ui.value.copy(searching = false, error = e.message ?: "搜索失败")
            }
        }
    }

    /** 打开某个仓库（列出其 GGUF 文件）。 */
    fun openRepo(repo: String) {
        _ui.value = _ui.value.copy(repoInput = repo, activeRepo = repo)
        listFiles()
    }

    /** 把网络异常翻译成可操作提示（区分状态码/超时/解析）。 */
    private fun describeListError(e: Throwable): String {
        val msg = e.message ?: ""
        return when {
            e is retrofit2.HttpException -> when (e.code()) {
                400 -> "仓库地址不合法或不存在（HTTP 400），请检查仓库 ID 是否填写正确"
                401, 403 -> "无权访问该仓库（HTTP ${e.code()}），可能需要登录或该仓库为私有"
                404 -> "仓库不存在（HTTP 404），请检查仓库 ID"
                429 -> "请求过于频繁（HTTP 429），请稍后重试"
                in 500..599 -> "服务器暂时不可用（HTTP ${e.code()}），请稍后重试"
                else -> "请求失败（HTTP ${e.code()}）"
            }
            e is java.net.SocketTimeoutException || msg.contains("timeout", true) ->
                "连接超时，网络较慢或不可达，请重试"
            e is java.io.IOException || msg.contains("Failed to connect", true) ->
                "网络连接失败，请检查网络后重试"
            else -> "读取仓库失败：${msg.ifBlank { e::class.java.simpleName }}"
        }
    }

    /** 退出文件列表，回到搜索结果。 */
    fun closeRepo() {
        _ui.value = _ui.value.copy(activeRepo = "", files = emptyList(), listError = null)
    }

    val listFiles: () -> Unit = {
        viewModelScope.launch {
            // 关键是清空 listError：进入仓库先按"待加载"处理，
            // 失败时写 listError 让 UI 显示错误卡片，绝不落到"没找到"分支。
            _ui.value = _ui.value.copy(loading = true, error = null, listError = null, files = emptyList())
            LogSystem.info("aibox.ui.download", "DownloadVM: listing files for ${_ui.value.repoInput}")
            runCatching {
                val src = container.sourceById(_ui.value.currentSourceId)
                src.listGgufFiles(_ui.value.repoInput)
            }.onSuccess { files ->
                _ui.value = _ui.value.copy(loading = false, files = files, listError = null)
            }.onFailure { e ->
                LogSystem.warn("aibox.ui.download", "DownloadVM: list files failed: ${e.message}")
                // 只写 listError，不再写 error（后者会弹 snackbar 且与"没找到"同时出现）
                _ui.value = _ui.value.copy(loading = false, files = emptyList(), listError = describeListError(e))
            }
        }
        Unit
    }

    // ==================== 下载 ====================

    /** 开始 / 继续下载（已有临时文件时自动续传）。 */
    fun download(repoId: String, file: RemoteGgufFile) {
        val key = file.path
        if (taskOf(key).state == TaskState.RUNNING) return
        val dest = destOf(key)

        // 存储不足预检（可操作提示，不让它下载到一半才失败）。
        // 保留 200MB 余量给系统/解压；sizeBytes<=0 表示仓库未给大小，跳过。
        val required = file.sizeBytes
        if (required > 0) {
            val free = runCatching { dest.parentFile?.usableSpace ?: -1L }.getOrDefault(-1L)
            if (free in 0..(required + 200L * 1024 * 1024)) {
                val needGB = "%.2f GB".format(required / 1024.0 / 1024 / 1024)
                val freeGB = "%.2f GB".format(free / 1024.0 / 1024 / 1024)
                _ui.value = _ui.value.copy(
                    error = "存储空间不足：需 $needGB，当前可用 $freeGB。请清理空间或换更小的量化版本。"
                )
                setTask(key, nextSession(key)) { it.copy(state = TaskState.FAILED, speed = 0) }
                return
            }
        }

        val session = nextSession(key)
        setTask(key, session) {
            it.copy(
                state = TaskState.RUNNING,
                percent = if (dest.exists() && dest.length() > 0) it.percent else 0,
                speed = 0
            )
        }

        viewModelScope.launch {
            val primary = container.sourceById(_ui.value.currentSourceId)

            suspend fun tryDownload(src: ModelSource): Result<Unit> = runCatching {
                container.downloadManager.download(
                    url = src.fileUrl(repoId, key),
                    destFile = dest
                ) { p ->
                    setTask(key, session) {
                        it.copy(
                            state = TaskState.RUNNING,
                            percent = p.percent,
                            downloaded = p.bytesDownloaded,
                            total = p.totalBytes,
                            speed = p.bytesPerSecond
                        )
                    }
                }.getOrThrow()
                container.modelRepository.registerDownloaded(
                    filePath = dest.absolutePath,
                    name = dest.nameWithoutExtension
                )
                Unit
            }

            var result = tryDownload(primary)
            val paused = result.exceptionOrNull() is DownloadPausedException
            // hf-mirror.com 失败 → 可选回退到 hf-mirror.net（暂停不算失败）
            if (result.isFailure && !paused && primary.id == "hf_mirror" && _ui.value.hfMirrorFallback) {
                LogSystem.warn(
                    "aibox.ui.download",
                    "DownloadVM: hf-mirror.com failed, retry via hf-mirror.net (${result.exceptionOrNull()?.message})"
                )
                result = tryDownload(container.hfMirrorNetSource)
            }

            result.onSuccess {
                LogSystem.info("aibox.ui.download", "DownloadVM: $key done")
                setTask(key, session) {
                    it.copy(state = TaskState.DONE, percent = 100, speed = 0)
                }
                com.aibox.util.notify.InAppNotifier.show("下载完成：$key")
            }.onFailure { e ->
                if (e is DownloadPausedException) {
                    setTask(key, session) { it.copy(state = TaskState.PAUSED, speed = 0) }
                } else {
                    setTask(key, session) { it.copy(state = TaskState.FAILED, speed = 0) }
                    _ui.value = _ui.value.copy(error = e.message ?: "下载失败")
                }
            }
        }
    }

    /** 一键下载推荐模型 */
    fun downloadPrefab(p: PrefabModel) {
        download(p.repo, RemoteGgufFile(path = p.file, sizeBytes = 0, lastModified = ""))
    }

    fun clearError() { _ui.value = _ui.value.copy(error = null) }
}

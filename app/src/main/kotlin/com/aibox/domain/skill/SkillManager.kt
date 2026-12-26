package com.aibox.domain.skill

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

data class SkillInfo(
    val slug: String,
    val name: String,
    val description: String,
    val body: String,
    val enabled: Boolean,
    val builtin: Boolean,
    val bundledFiles: List<String>
)

/**
 * 本地 Skill（Agent Skills `SKILL.md` 规范）管理器。
 *
 * 目录结构：filesDir/skills/<slug>/SKILL.md（同级可放 scripts/、references/、assets/）。
 * proot 容器启动时把 skillsDir 整体挂载到容器内 /skills（只读使用），
 * 因此脚本在容器内路径恒为 /skills/<slug>/<相对路径>。
 */
class SkillManager(private val appContext: Context) {
    val skillsDir: File get() = File(appContext.filesDir, "skills")
    private val prefs by lazy { appContext.getSharedPreferences("skill_prefs", Context.MODE_PRIVATE) }
    private val mountPrefs by lazy { appContext.getSharedPreferences("skill_mounts", Context.MODE_PRIVATE) }
    private val mutex = Mutex()
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    private val _skills = MutableStateFlow<List<SkillInfo>>(emptyList())
    val skills: StateFlow<List<SkillInfo>> = _skills.asStateFlow()

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureSeededInternal()
            _skills.value = scanSkills()
        }
    }

    private fun ensureSeededInternal() {
        skillsDir.mkdirs()
        val hidden = prefs.getStringSet("hidden_builtin_slugs", emptySet()).orEmpty()
        if (prefs.getBoolean("builtin_seeded_v1", false)) return
        builtinSeed().forEach { (slug, name, desc, body, extraFiles) ->
            if (slug !in hidden) {
                val dir = File(skillsDir, slug)
                if (!File(dir, "SKILL.md").exists()) {
                    writeSkillDir(dir, slug, name, desc, body, extraFiles)
                }
            }
        }
        prefs.edit().putBoolean("builtin_seeded_v1", true).apply()
        // 默认开启所有内置技能（可通过 stringSet 缺省语义推导）
        if (!prefs.contains("enabled_slugs_initialized")) {
            val allEnabled = File(skillsDir, "").listFiles()?.map { it.name }.orEmpty().toSet()
            prefs.edit()
                .putStringSet("enabled_slugs", HashSet(allEnabled))
                .putBoolean("enabled_slugs_initialized", true)
                .apply()
        }
    }

    private fun enabledSet(): MutableSet<String> {
        if (!prefs.getBoolean("enabled_slugs_initialized", false)) return mutableSetOf()
        return prefs.getStringSet("enabled_slugs", emptySet()).orEmpty().toMutableSet()
    }

    private fun scanSkills(): List<SkillInfo> {
        val enabled = enabledSet()
        return skillsDir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
            .orEmpty()
            .mapNotNull { dir ->
                val md = File(dir, "SKILL.md")
                if (!md.isFile) return@mapNotNull null
                runCatching {
                    val raw = md.readText(Charsets.UTF_8).take(512_000)
                    val (meta, body) = parseFrontmatter(raw)
                    val slug = dir.name
                    val files = listRelativeFiles(dir)
                    SkillInfo(
                        slug = slug,
                        name = meta["name"]?.takeIf { it.isNotBlank() } ?: slug,
                        description = meta["description"]?.takeIf { it.isNotBlank() } ?: body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(100),
                        body = body,
                        enabled = slug in enabled,
                        builtin = slug.startsWith("builtin-"),
                        bundledFiles = files
                    )
                }.onFailure { LogSystem.warn("aibox.skill", "parse skill failed: ${dir.name} -> ${it.message}") }
                    .getOrNull()
            }
            .sortedWith(compareByDescending<SkillInfo> { it.builtin }.thenBy { it.name })
    }

    fun listBundledFiles(slug: String): List<String> = listRelativeFiles(File(skillsDir, slug))

    fun dirOf(slug: String): File = File(skillsDir, slug)

    fun findSkill(nameOrSlug: String): SkillInfo? {
        val q = nameOrSlug.trim()
        if (q.isEmpty()) return null
        val all = _skills.value
        return all.firstOrNull { it.slug.equals(q, ignoreCase = true) }
            ?: all.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: all.firstOrNull { it.name.contains(q, ignoreCase = true) || it.slug.contains(q, ignoreCase = true) }
    }

    fun resolveSkillFile(slug: String, relativePath: String): File? = runCatching {
        val root = File(skillsDir, slug).canonicalFile
        val target = File(root, relativePath.trim().removePrefix("/")).canonicalFile
        if (target.path != root.path && target.path.startsWith(root.path + File.separator) && target.isFile) target else null
    }.getOrNull()

    suspend fun setEnabled(slug: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val set = enabledSet()
            if (enabled) set.add(slug) else set.remove(slug)
            prefs.edit()
                .putStringSet("enabled_slugs", HashSet(set))
                .putBoolean("enabled_slugs_initialized", true)
                .apply()
            _skills.value = scanSkills()
        }
    }

    suspend fun saveSkill(originalSlug: String?, name: String, description: String, body: String): Result<String> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    val cleanName = name.trim().ifBlank { "未命名技能" }
                    val cleanDesc = description.trim().replace('\n', ' ').ifBlank { cleanName }
                    val slug = if (originalSlug != null) originalSlug else uniqueSlug(cleanName)
                    val existingFiles = if (originalSlug != null) File(skillsDir, slug).let { d ->
                        listRelativeFiles(d).associateWith { rel -> File(d, rel).readBytes() }
                    } else emptyMap()
                    val dir = File(skillsDir, slug)
                    writeSkillDir(dir, slug, cleanName, cleanDesc, body.trim(), emptyMap())
                    existingFiles.forEach { (rel, bytes) ->
                        if (rel != "SKILL.md") {
                            val f = File(dir, rel)
                            f.parentFile?.mkdirs()
                            f.writeBytes(bytes)
                        }
                    }
                    if (originalSlug == null) {
                        val set = enabledSet().apply { add(slug) }
                        prefs.edit().putStringSet("enabled_slugs", HashSet(set)).putBoolean("enabled_slugs_initialized", true).apply()
                    }
                    _skills.value = scanSkills()
                    Result.success(slug)
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
        }

    suspend fun deleteSkill(slug: String): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (slug.startsWith("builtin-")) {
                val hidden = prefs.getStringSet("hidden_builtin_slugs", emptySet()).orEmpty() + slug
                prefs.edit().putStringSet("hidden_builtin_slugs", HashSet(hidden)).apply()
            }
            File(skillsDir, slug).deleteRecursively()
            val set = enabledSet().apply { remove(slug) }
            prefs.edit().putStringSet("enabled_slugs", HashSet(set)).apply()
            _skills.value = scanSkills()
        }
    }

    // ---------------- 会话级显式挂载 ----------------

    private fun mountKey(sessionId: Long): String = "mounted_" + if (sessionId <= 0L) "draft" else sessionId.toString()

    fun getMountedSlugs(sessionId: Long): Set<String> =
        mountPrefs.getStringSet(mountKey(sessionId), emptySet()).orEmpty()

    fun setMountedSlugs(sessionId: Long, slugs: Set<String>) {
        mountPrefs.edit().putStringSet(mountKey(sessionId), HashSet(slugs)).apply()
    }

    /** 会话落库拿到真实 sessionId 后迁移草稿挂载。 */
    fun migrateDraftMounts(newSessionId: Long) {
        if (newSessionId <= 0L) return
        val draft = mountPrefs.getStringSet(mountKey(0L), emptySet()).orEmpty()
        if (draft.isNotEmpty()) {
            val merged = getMountedSlugs(newSessionId) + draft
            setMountedSlugs(newSessionId, merged)
            mountPrefs.edit().remove(mountKey(0L)).apply()
        }
    }

    /** 生成注入模型上下文的技能提示（仅非角色会话调用）。 */
    fun buildContextHint(sessionId: Long): String {
        val enabledSkills = _skills.value.filter { it.enabled }
        if (enabledSkills.isEmpty()) return ""
        val mounted = getMountedSlugs(sessionId)
        val mountedList = enabledSkills.filter { it.slug in mounted }
        val sb = StringBuilder()
        if (mountedList.isNotEmpty()) {
            sb.append("【本会话已挂载技能】请严格按以下技能规范处理相关任务（不要向用户逐字复述规则本身）：\n")
            mountedList.forEach { s ->
                sb.append("\n--- 技能：").append(s.name).append(" ---\n")
                sb.append(s.body.take(10_000))
                if (s.body.length > 10_000) sb.append("\n（正文过长已截断，可用 skill_load 工具读取完整版）")
                sb.append('\n')
            }
        }
        val indexLines = enabledSkills.joinToString("\n") { s ->
            "- ${s.name}（slug=${s.slug}）：${s.description.lineSequence().first().take(90)}"
        }
        sb.append("\n【可用技能索引】当任务与下列技能匹配且未在上方挂载时，调用 skill_load 工具读取完整技能手册后再执行：\n")
            .append(indexLines)
        return sb.toString()
    }

    // ---------------- 导入 ----------------

    suspend fun importZip(uri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        _importing.value = true
        try {
            val tmp = File(appContext.cacheDir, "skill-import-${System.currentTimeMillis()}.zip")
            try {
                appContext.contentResolver.openInputStream(uri)?.use { ins ->
                    tmp.outputStream().use { out -> ins.copyTo(out) }
                } ?: return@withContext Result.failure(IllegalStateException("无法读取所选 zip 文件"))
                importZipFileInternal(tmp)
            } finally {
                tmp.delete()
            }
        } finally {
            _importing.value = false
        }
    }

    suspend fun importFromUrl(url: String): Result<String> = withContext(Dispatchers.IO) {
        _importing.value = true
        try {
            val clean = url.trim()
            require(clean.startsWith("http://") || clean.startsWith("https://")) { "请输入以 http(s):// 开头的链接" }
            val req = Request.Builder().url(clean).header("User-Agent", "AIBox-Skill-Importer/1.0").get().build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("下载失败：HTTP ${resp.code}")
                val body = resp.body ?: throw IllegalStateException("空响应体")
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (clean.substringBefore('?').endsWith(".zip", ignoreCase = true) || contentType.contains("zip")) {
                    val tmp = File(appContext.cacheDir, "skill-url-${System.currentTimeMillis()}.zip")
                    try {
                        body.byteStream().use { ins -> tmp.outputStream().use { out -> ins.copyTo(out) } }
                        val r = importZipFileInternal(tmp)
                        if (r.isSuccess) return@withContext Result.success("已从链接导入 ${r.getOrDefault(0)} 个技能")
                        return@withContext r.map { "导入失败" }
                    } finally {
                        tmp.delete()
                    }
                } else {
                    val bytes = body.byteStream().use { it.readBytes() }
                    require(bytes.size <= 4 * 1024 * 1024) { "文件过大（超过 4MB）" }
                    val text = bytes.toString(Charsets.UTF_8)
                    return@withContext importMarkdownText(text, clean.substringAfterLast('/').substringBefore('.'))
                }
            }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            _importing.value = false
        }
    }

    suspend fun importMarkdownUri(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        _importing.value = true
        try {
            val name = queryDisplayName(uri)?.substringBeforeLast('.') ?: "imported-skill"
            val text = appContext.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(4_000_000) }
                ?: return@withContext Result.failure(IllegalStateException("无法读取所选文件"))
            importMarkdownText(text, name)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            _importing.value = false
        }
    }

    private suspend fun importMarkdownText(text: String, fallbackName: String): Result<String> = mutex.withLock {
        runCatching {
            val (meta, body) = parseFrontmatter(text)
            val name = meta["name"]?.takeIf { it.isNotBlank() } ?: fallbackName.ifBlank { "导入技能" }
            val desc = meta["description"]?.takeIf { it.isNotBlank() } ?: body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(100)
            val slug = uniqueSlug(slugify(name))
            val dir = File(skillsDir, slug)
            writeSkillDir(dir, slug, name, desc, body, emptyMap())
            val set = enabledSet().apply { add(slug) }
            prefs.edit().putStringSet("enabled_slugs", HashSet(set)).putBoolean("enabled_slugs_initialized", true).apply()
            _skills.value = scanSkills()
            slug
        }
    }

    private suspend fun importZipFileInternal(zipFile: File): Result<Int> = mutex.withLock {
        runCatching {
            val staging = File(skillsDir, ".staging-${System.currentTimeMillis()}").apply { mkdirs() }
            try {
                val rootCanonical = staging.canonicalFile
                var totalBytes = 0L
                ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
                    while (true) {
                        val e = zis.nextEntry ?: break
                        try {
                            val rel = e.name.removePrefix("./").trimEnd('/')
                            if (rel.isBlank() || rel.startsWith("/") || rel.split('/').any { it == ".." } || "__MACOSX" in rel) continue
                            val target = File(staging, rel)
                            val parent = target.parentFile?.canonicalFile ?: continue
                            if (!parent.path.startsWith(rootCanonical.path + File.separator) && parent.path != rootCanonical.path) continue
                            if (e.isDirectory) {
                                target.mkdirs()
                            } else {
                                target.parentFile?.mkdirs()
                                target.outputStream().use { out ->
                                    val buf = ByteArray(32 * 1024)
                                    while (true) {
                                        val n = zis.read(buf)
                                        if (n <= 0) break
                                        out.write(buf, 0, n)
                                        totalBytes += n
                                        require(totalBytes <= 128L * 1024 * 1024) { "解压内容超过 128MB 上限" }
                                    }
                                }
                            }
                        } finally {
                            runCatching { zis.closeEntry() }
                        }
                    }
                }
                // 找出所有 SKILL.md 所在目录作为独立技能根（外层技能内的嵌套示例 SKILL.md 不重复导入）
                val mdFiles = staging.walkTopDown().filter { it.isFile && it.name == "SKILL.md" }.toList()
                val roots = mdFiles.map { it.parentFile!!.canonicalFile }
                    .sortedBy { it.path.length }
                    .fold(mutableListOf<File>()) { acc, dir ->
                        if (acc.none { root -> dir.path.startsWith(root.path + File.separator) || dir.path == root.path }) acc.add(dir)
                        acc
                    }
                require(roots.isNotEmpty()) { "zip 内未找到 SKILL.md（支持根目录直接放 SKILL.md，或每个子文件夹各放一个）" }

                val enabled = enabledSet()
                var count = 0
                for (skillRoot in roots) {
                    val md = File(skillRoot, "SKILL.md")
                    val raw = md.readText(Charsets.UTF_8).take(512_000)
                    val (meta, body) = parseFrontmatter(raw)
                    val slug = uniqueSlug(slugify(meta["name"]?.takeIf { it.isNotBlank() } ?: skillRoot.name))
                    val targetDir = File(skillsDir, slug)
                    skillRoot.copyRecursively(targetDir, overwrite = true)
                    // 规范化 frontmatter 补齐 description 缺失但正文存在的技能，同时保留原始 SKILL.md 内容
                    if (meta["name"].isNullOrBlank() || meta["description"].isNullOrBlank()) {
                        val finalName = meta["name"]?.takeIf { it.isNotBlank() } ?: skillRoot.name
                        val finalDesc = meta["description"]?.takeIf { it.isNotBlank() }
                            ?: body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(100)
                        writeSkillDir(targetDir, finalName, finalName, finalDesc, body, emptyMap(), preserveExistingFiles = true)
                    }
                    enabled.add(slug)
                    count++
                }
                prefs.edit().putStringSet("enabled_slugs", HashSet(enabled)).putBoolean("enabled_slugs_initialized", true).apply()
                _skills.value = scanSkills()
                count
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    // ---------------- 工具方法 ----------------

    private fun writeSkillDir(
        dir: File,
        slug: String,
        name: String,
        description: String,
        body: String,
        extraFiles: Map<String, String>,
        preserveExistingFiles: Boolean = false
    ) {
        dir.mkdirs()
        val safeSlug = slug.ifBlank { dir.name }
        val frontmatterName = if (name.isBlank()) safeSlug else name.replace('\n', ' ').trim()
        val frontmatterDesc = description.replace('\n', ' ').replace("\"", "'").trim()
        val content = "---\nname: \"$frontmatterName\"\ndescription: \"$frontmatterDesc\"\n---\n\n${body.trim()}\n"
        File(dir, "SKILL.md").writeText(content, Charsets.UTF_8)
        extraFiles.forEach { (rel, text) ->
            val f = File(dir, rel)
            if (!preserveExistingFiles || !f.exists()) {
                f.parentFile?.mkdirs()
                f.writeText(text, Charsets.UTF_8)
                if (rel.startsWith("scripts/")) f.setExecutable(true, false)
            }
        }
    }

    private fun listRelativeFiles(dir: File): List<String> {
        if (!dir.isDirectory) return emptyList()
        val base = dir.canonicalPath
        return dir.walkTopDown().filter { it.isFile }.map {
            it.canonicalPath.removePrefix(base).trimStart(File.separatorChar)
        }.sorted().take(200).toList()
    }

    private fun slugify(raw: String): String {
        val s = raw.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-').take(40)
        return if (s.isNotBlank()) s else "skill-" + (raw.hashCode().and(0x7fffffff)).toString(16)
    }

    private fun uniqueSlug(base: String): String {
        val b = slugify(base)
        var candidate = b
        var i = 2
        while (File(skillsDir, candidate).exists()) {
            candidate = "$b-$i"
            i++
        }
        return candidate
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    companion object {
        fun parseFrontmatter(raw: String): Pair<Map<String, String>, String> {
            val text = raw.replace("\r\n", "\n")
            if (!text.startsWith("---\n")) return emptyMap<String, String>() to text.trim()
            val rest = text.removePrefix("---\n")
            val endIdx = rest.indexOf("\n---")
            if (endIdx < 0) return emptyMap<String, String>() to text.trim()
            val yaml = rest.substring(0, endIdx)
            val bodyStart = endIdx + 4
            val body = rest.substring(bodyStart).trim()
            val map = mutableMapOf<String, String>()
            yaml.lines().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith('#') || line.startsWith(' ') || line.startsWith('\t')) return@forEach
                val idx = trimmed.indexOf(':')
                if (idx > 0) {
                    val key = trimmed.substring(0, idx).trim()
                    var value = trimmed.substring(idx + 1).trim()
                    if ((value.startsWith("\"") && value.endsWith("\"") && value.length >= 2) ||
                        (value.startsWith("'") && value.endsWith("'") && value.length >= 2)
                    ) value = value.substring(1, value.length - 1)
                    map[key] = value
                }
            }
            return map.toMap() to body
        }

        private fun builtinSeed(): List<BuiltinSeed> = listOf(
            BuiltinSeed(
                slug = "builtin-polish",
                name = "中文润色与结构排版",
                desc = "润色中文表达、消除语病、调整语气风格，并优化 Markdown 结构与可读性",
                body = """
                # 中文润色与结构排版

                当你收到润色、改写、扩写或精简文本的任务时：
                1. 先识别原文语气与目标读者；用户未指定风格时保留原意与原口吻，不擅自拔高或加夸张词。
                2. 修正语病、错别字、指代不清与冗余重复；长句拆分为节奏适中的句子，一段只讲一个核心点。
                3. 排版遵循：标题层级清晰（不跳级）、列表项结构对称、重点适度加粗、代码与命令用行内反引号或代码块；表格只在对比多列信息时使用。
                4. 输出顺序：先直接给出润色后的完整成稿，再用 2~4 条简短要点说明关键修改（用户说「只要成稿」时不附说明）。
                """.trimIndent(),
                extraFiles = emptyMap()
            ),
            BuiltinSeed(
                slug = "builtin-code-review",
                name = "代码分级审查",
                desc = "按阻断问题、潜在缺陷、性能与安全、可维护性四级输出结构化代码审查意见",
                body = """
                # 代码分级审查

                审查用户给出的代码片段、工作区文件或仓库目录时：
                1. 若代码在工作区文件中，先用 file_read / workspace_list 读取上下文再下结论，不要凭空猜测未提供的函数实现。
                2. 按以下严重度分级列出问题：
                   - 【阻断】会导致崩溃、编译失败、数据损坏或安全漏洞的问题（必须给出触发条件与最小修复代码）；
                   - 【缺陷】特定输入或边界下行为错误（空值、越界、时区、字符编码、并发竞争等）；
                   - 【风险】性能热点、资源泄漏（未关闭流/连接）、异常吞没；
                   - 【建议】命名、结构拆分与可读性改进（控制数量，不吹毛求疵）。
                3. 每条格式：文件名与行号/函数名 → 问题描述 → 修复建议（附精简 diff 或代码片段）。没有问题就明确说「未发现阻断性问题」，不要编造问题凑数。
                """.trimIndent(),
                extraFiles = emptyMap()
            ),
            BuiltinSeed(
                slug = "builtin-file-stats",
                name = "工作区文件盘点",
                desc = "统计工作区 uploads 或指定目录的文件数量、体积与类型分布，协助归类整理",
                body = """
                # 工作区文件盘点

                技能附带脚本：`scripts/file_stats.sh`（容器内完整路径 `/skills/builtin-file-stats/scripts/file_stats.sh`）。

                使用步骤：
                1. 用 `workspace_list` 或直接运行脚本确认目标目录（用户上传文件默认在 `/workspace/uploads`）。
                2. 若已安装 Linux 底座，用 `linux_exec` 执行：`sh /skills/builtin-file-stats/scripts/file_stats.sh /workspace/uploads`（参数可换成 `/workspace` 或 `/workspace/downloads`）。若未装底座走宿主 sh，脚本同样兼容。
                3. 根据脚本输出的按扩展名分类统计表，用简洁 Markdown 表格总结给用户，并在用户要求时给出整理建议（移动文件前须征得用户确认）。
                """.trimIndent(),
                extraFiles = mapOf(
                    "scripts/file_stats.sh" to """
                        #!/bin/sh
                        DIR="${'$'}{1:-/workspace/uploads}"
                        if [ ! -d "${'$'}DIR" ]; then
                          echo "目录不存在: ${'$'}DIR" >&2
                          exit 1
                        fi
                        echo "== 目录统计: ${'$'}DIR =="
                        find "${'$'}DIR" -type f 2>/dev/null | wc -l | xargs printf "总文件数: %s\n"
                        echo "== 按扩展名分布 =="
                        find "${'$'}DIR" -type f 2>/dev/null | awk -F/ '{ n=split(${'$'}0,a,"/"); name=a[n]; ext="(none)"; pos=index(name,"."); if (pos>0) { ext=name; sub(/^.*\./,"",ext); ext=tolower(ext) } cnt[ext]++ } END { for (k in cnt) printf "%-14s %d\n", k, cnt[k] }' | sort -k2 -nr | head -n 30
                    """.trimIndent()
                )
            ),
            BuiltinSeed(
                slug = "builtin-pdf-extract",
                name = "PDF 文本提取",
                desc = "将工作区 uploads 中的 PDF 批量提取为纯文本文件并保存到 outputs 目录",
                body = """
                # PDF 文本提取

                技能附带脚本：`scripts/extract_pdf.py`（容器内路径 `/skills/builtin-pdf-extract/scripts/extract_pdf.py`，使用 `pypdf` 解析）。

                使用步骤：
                1. 确认用户上传的 PDF 文件名（在 `uploads/` 目录，先用 `workspace_list` 查看）。
                2. 检查依赖：Debian 底座优先执行 `apt-get update -qq && apt-get install -y --no-install-recommends python3-pypdf`；若找不到该包，用 `pip3 install --break-system-packages pypdf`（Alpine 用 `pip3 install --break-system-packages pypdf` 或 `apk add py3-pypdf`）。已经能 `import pypdf` 时跳过安装。
                3. 执行提取：
                   `python3 /skills/builtin-pdf-extract/scripts/extract_pdf.py /workspace/uploads/文件名.pdf /workspace/outputs/提取结果.txt`
                4. 脚本成功后告知用户产物相对路径（`outputs/提取结果.txt`），并用 `file_read` 读取部分内容做摘要或按用户后续要求处理。扫描版纯图片 PDF 若提取字符数为 0，明确告知用户该 PDF 无文字层需要 OCR，不要编造内容。
                """.trimIndent(),
                extraFiles = mapOf(
                    "scripts/extract_pdf.py" to """
                        #!/usr/bin/env python3
                        import sys
                        try:
                            from pypdf import PdfReader
                        except ImportError:
                            print("缺少依赖 pypdf，请先安装（apt install python3-pypdf 或 pip3 install --break-system-packages pypdf）", file=sys.stderr)
                            sys.exit(2)

                        def main():
                            if len(sys.argv) < 3:
                                print("用法: extract_pdf.py <输入.pdf> <输出.txt>", file=sys.stderr)
                                sys.exit(64)
                            src, dst = sys.argv[1], sys.argv[2]
                            reader = PdfReader(src)
                            parts = []
                            for i, page in enumerate(reader.pages, start=1):
                                try:
                                    txt = page.extract_text() or ""
                                except Exception as exc:
                                    txt = "[第 %d 页提取异常: %s]" % (i, exc)
                                parts.append("=== 第 %d 页 ===\n%s" % (i, txt))
                            text = "\n\n".join(parts)
                            with open(dst, "w", encoding="utf-8") as f:
                                f.write(text)
                            print("页数: %d, 提取字符数: %d, 输出: %s" % (len(reader.pages), len(text), dst))

                        if __name__ == "__main__":
                            main()
                    """.trimIndent()
                )
            )
        )

        private data class BuiltinSeed(
            val slug: String,
            val name: String,
            val desc: String,
            val body: String,
            val extraFiles: Map<String, String>
        )
    }
}

/** 跨模块共享 SkillManager 单例。 */
object SkillProvider {
    @Volatile private var instance: SkillManager? = null

    fun manager(context: Context): SkillManager =
        instance ?: synchronized(this) {
            instance ?: SkillManager(context.applicationContext).also { instance = it }
        }
}

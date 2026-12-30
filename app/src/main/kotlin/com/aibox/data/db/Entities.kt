package com.aibox.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "models")
data class ModelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val filePath: String,
    val sizeMb: Long,
    val quant: String?,
    val params: String?,
    val arch: String?,
    val addedAt: Long,
    val lastUsedAt: Long,
    val isFavorite: Boolean
)

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val modelId: Long?,
    val createdAt: Long,
    val lastUsedAt: Long = 0,
    val messageCount: Int = 0,
    val modelPath: String? = null,
    /** 会话模式："CHAT" / "AGENT" / "ROLEPLAY"。 */
    @ColumnInfo(defaultValue = "CHAT")
    val mode: String = "CHAT",
    /** 角色扮演绑定的 AI 角色 id；null = 非角色扮演。 */
    val characterId: Long? = null,
    /** 角色扮演绑定的用户身份 id；null = 未选身份。 */
    val personaId: Long? = null,
    /** AI 群聊归属群 id（roleplay_groups.id）；null = 普通角色会话。 */
    val groupId: Long? = null
)

/**
 * AI 角色（角色扮演）。
 *
 * 与 [PersonaEntity] 分开：一个是“模型扮演谁”，一个是“用户是谁”，
 * 会话记得同时绑定两者，换角色不会污染用户身份。
 */
@Entity(tableName = "characters")
data class CharacterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** 头像 emoji（无图片时的兜底）。 */
    val emoji: String = "🙂",
    /** 一句话简介，列表里展示。 */
    val description: String = "",
    /** 角色设定（system prompt 的主体）。 */
    val systemPrompt: String = "",
    /** 开场白 / 进入会话时的第一句话。 */
    val greeting: String = "",
    /** 角色卡片图片 content URI（SAF 持久化，空串表示纯色卡片）。 */
    val cardImageUri: String = "",
    /** 独立头像图片 content URI；与卡片图不同时使用。 */
    val avatarImageUri: String = "",
    /** true=头像复用卡片图（cardImageUri），false=用 avatarImageUri。 */
    val avatarUseCard: Boolean = true,
    /** 角色性格（独立字段，注入 system prompt）。 */
    val personality: String = "",
    /** 角色所属世界观（独立字段，注入 system prompt）。 */
    val worldview: String = "",
    /** 角色绑定模型类型：""=跟随当前，"local"=本地模型，"cloud"=云端配置。 */
    @ColumnInfo(defaultValue = "") val boundModelType: String = "",
    /** local 存 ModelEntity.filePath；cloud 存 CloudModelProfile.id 字符串。 */
    @ColumnInfo(defaultValue = "") val boundModelRef: String = "",
    /** 该角色能否读取总记忆（设置中的全局通用记忆）。 */
    @ColumnInfo(defaultValue = "1") val readGlobalMemory: Boolean = true,
    /** 该角色能否调用 memory_write 工具写入总记忆。 */
    @ColumnInfo(defaultValue = "0") val writeGlobalMemory: Boolean = false,
    /** Chub V2 system_prompt 覆盖指令（可选注入）。 */
    @ColumnInfo(defaultValue = "") val systemPromptOverride: String = "",
    /** Chub V2 post_history_instructions（尾插指令）。 */
    @ColumnInfo(defaultValue = "") val postHistoryInstructions: String = "",
    /** 多开场白 JSON 字符串数组（alternate_greetings）。 */
    @ColumnInfo(defaultValue = "") val alternateGreetingsJson: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long = 0
)

/**
 * 角色最终 system prompt：世界观 + 性格 + 角色设定按序拼接。
 * 贪心保留旧数据：老角色这三段为空时，结果就是原来的 systemPrompt。
 */
fun CharacterEntity.effectiveSystemPrompt(): String = buildString {
    if (worldview.isNotBlank()) append("世界观：").append(worldview.trim()).append('\n')
    if (personality.isNotBlank()) append("性格：").append(personality.trim()).append('\n')
    append(systemPrompt.trim())
}.trim()

/** 用户身份（角色扮演里的“我是谁”）。 */
@Entity(tableName = "personas")
data class PersonaEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    /** 用户身份头像本地 file:// URI（仅 UI 展示，不喂给模型）。 */
    @ColumnInfo(defaultValue = "") val avatarImageUri: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long = 0
)

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val role: String,
    val content: String,
    val ts: Long,
    val tokensPerSecond: Float,
    /** 附件 JSON（[com.aibox.data.model.ChatAttachment] 列表），空串表示无附件。 */
    @ColumnInfo(defaultValue = "")
    val attachmentsJson: String = "",
    /** 结构化时间线 JSON（[com.aibox.data.model.MsgPart] 列表），空串表示按 content 解析。 */
    @ColumnInfo(defaultValue = "")
    val partsJson: String = "",
    /** 版本历史 JSON（字符串列表），空串表示只有一个版本。 */
    @ColumnInfo(defaultValue = "")
    val versionsJson: String = "",
    /** 当前展示的版本下标。 */
    @ColumnInfo(defaultValue = "0")
    val versionIndex: Int = 0,
    /** 助手回复所属的用户消息版本（-1 = 不区分）。 */
    @ColumnInfo(defaultValue = "-1")
    val parentUserVersion: Int = -1,
    /** AI 群聊里这条 assistant 发言的角色 id；普通会话为 null。 */
    val speakerCharacterId: Long? = null
)

/**
 * 基准测试结果记录（P2 benchmark system）。
 *
 * 持久化 [com.aibox.infra.benchmark.BenchmarkResult] 的核心字段，便于历史查询与跨设备对比。
 * 索引列：[modelPath] / [backendName] / [timestamp]，[BenchmarkResultDao] 提供按这三个维度的查询。
 *
 * 字段说明见 [com.aibox.infra.benchmark.BenchmarkResult] / [com.aibox.infra.benchmark.BenchmarkSpec] / [com.aibox.infra.benchmark.EnvironmentSnapshot]。
 */
@Entity(tableName = "benchmark_results")
data class BenchmarkResultEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelPath: String,
    val backendName: String,
    val modelFormat: String?,
    val specPpSize: Int,
    val specTgSize: Int,
    val specRepCount: Int,
    /** config.threads；null = 后端自动决定 */
    val specThreads: Int?,
    /** config.kvQuant.name，如 "F16" / "Q8_0" */
    val specKvQuant: String,
    val ppTps: Double,
    val tgTps: Double,
    val ttftMs: Long,
    val totalTimeMs: Long,
    val peakMemoryBytes: Long,
    /** 能耗估算；null = 读取失败 / 不支持 */
    val energyMilliJoules: Long?,
    val deviceSoC: String,
    /** ThermalState.name，如 "COOL" / "WARM" */
    val thermalState: String,
    val backgroundCpuUsage: Int,
    val batteryLevel: Int,
    val chargingState: Boolean,
    val totalRamMb: Int,
    val freeRamMb: Int,
    val logFilePath: String?,
    val failed: Boolean,
    val errorMessage: String?,
    val timestamp: Long
)

/** 角色有效头像 URI：优先独立头像或复用卡片图（与 UI 圆头像一致）。 */
fun CharacterEntity.effectiveAvatarUri(): String =
    if (avatarUseCard) cardImageUri.ifBlank { avatarImageUri } else avatarImageUri.ifBlank { cardImageUri }

/** 通用记忆条目：scope = GLOBAL（总记忆，设置中管理）或 CHARACTER（角色记忆，按 characterId 归属）。 */
@Entity(tableName = "memory_entries")
data class MemoryEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "GLOBAL") val scope: String = "GLOBAL",
    val characterId: Long? = null,
    @ColumnInfo(defaultValue = "") val category: String = "",
    val content: String = "",
    @ColumnInfo(defaultValue = "1") val pinned: Boolean = true,
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    @ColumnInfo(defaultValue = "") val sourceLabel: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/** 世界书 / Lorebook 条目：关键词命中才注入。characterId 为 null 表示全局世界书。 */
@Entity(tableName = "lore_entries")
data class LoreEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val characterId: Long? = null,
    @ColumnInfo(defaultValue = "") val title: String = "",
    @ColumnInfo(defaultValue = "[]") val keysJson: String = "[]",
    val content: String = "",
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)



/** AI 群聊（AI Groups）定义：一群角色 + 群设定 + 发言模式。 */
@Entity(tableName = "roleplay_groups")
data class RoleplayGroupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(defaultValue = "") val scenario: String = "",
    @ColumnInfo(defaultValue = "[]") val memberIdsJson: String = "[]",
    /** "auto" = 智能邀请（默认新建群）； "rotate" = 轮流接话（@ 点名优先）； "round" = 全员接龙。 */
    @ColumnInfo(defaultValue = "rotate") val speakMode: String = "rotate",
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long = 0L,
    /** 话痨度权重（0.6 安静 / 1.0 适中 / 1.6 热闹），仅 speakMode="auto" 生效。 */
    @ColumnInfo(defaultValue = "1.0") val talkativeness: Float = 1.0f,
    /** 单轮群成员最多发言条数上限（防互聊停不下来），仅 speakMode="auto" 生效。 */
    @ColumnInfo(defaultValue = "4") val maxRepliesPerTurn: Int = 4,
    /** 自由围观：允许 AI 之间在条数上限内多接几轮，默认关。 */
    @ColumnInfo(defaultValue = "0") val observeMode: Boolean = false,
)

fun RoleplayGroupEntity.memberIds(): List<Long> =
    runCatching {
        val arr = org.json.JSONArray(memberIdsJson)
        (0 until arr.length()).map { arr.optLong(it, -1L) }.filter { it > 0L }.distinct()
    }.getOrDefault(emptyList())

fun buildGroupMemberIdsJson(ids: List<Long>): String = org.json.JSONArray(ids.distinct()).toString()

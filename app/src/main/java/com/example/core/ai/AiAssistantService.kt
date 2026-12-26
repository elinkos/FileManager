package com.example.core.ai

import androidx.compose.runtime.Immutable
import com.example.core.backend.IoDispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

@Immutable
data class AiSkill(
    val id: String,
    val name: String,
    val systemPrompt: String,
    val isBuiltIn: Boolean = false,
    val enabled: Boolean = true
)

class AiAssistantService {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun testConnection(baseUrl: String, apiKey: String, model: String): Result<String> {
        return sendChat(
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = model,
            systemPrompt = "Reply briefly with OK.",
            userPrompt = "ping"
        )
    }

    suspend fun runSkill(
        baseUrl: String,
        apiKey: String,
        model: String,
        skill: AiSkill,
        userPrompt: String,
        metadataContext: String? = null
    ): Result<String> {
        val fullUser = buildString {
            if (!metadataContext.isNullOrBlank()) {
                append("当前目录元数据（仅名称与大小，不含文件内容）：\n")
                append(metadataContext.take(4000))
                append("\n\n")
            }
            append(userPrompt.ifBlank { "请根据以上信息给出建议" })
        }
        return sendChat(
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = model,
            systemPrompt = skill.systemPrompt,
            userPrompt = fullUser
        )
    }

    private suspend fun sendChat(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String
    ): Result<String> = withContext(IoDispatchers.heavy) {
        runCatching {
            val cleanBase = baseUrl.trim().trimEnd('/')
            require(cleanBase.startsWith("http://") || cleanBase.startsWith("https://")) {
                "接口地址需以 http:// 或 https:// 开头"
            }
            require(model.isNotBlank()) { "请填写模型名称" }

            val endpoint = when {
                cleanBase.endsWith("/chat/completions") -> cleanBase
                cleanBase.endsWith("/v1") -> "$cleanBase/chat/completions"
                else -> "$cleanBase/v1/chat/completions"
            }

            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", userPrompt)
                })
            }

            val payload = JSONObject().apply {
                put("model", model.trim())
                put("messages", messages)
                put("temperature", 0.3)
            }

            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(payload.toString().toRequestBody(jsonMedia))
            if (apiKey.isNotBlank()) {
                reqBuilder.addHeader("Authorization", "Bearer ${apiKey.trim()}")
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching {
                        JSONObject(bodyStr).optJSONObject("error")?.optString("message")
                    }.getOrNull().orEmpty()
                    throw IllegalStateException("请求失败 (${resp.code}): ${errMsg.ifBlank { bodyStr.take(180) }}")
                }
                val root = JSONObject(bodyStr)
                val content = root.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    ?.trim()
                if (content.isNullOrBlank()) {
                    throw IllegalStateException("返回内容为空")
                }
                content
            }
        }
    }

    companion object {
        val builtInSkills: List<AiSkill> = listOf(
            AiSkill(
                id = "skill_classify",
                name = "智能分类",
                systemPrompt = "你是安卓文件管理器的分类助手。仅根据给出的目录名和文件列表元数据，判断最合适的合集类型（漫画/音乐专辑/剧集/课程/项目/相册/压缩包合集）与建议标签，给出简洁中文结论。",
                isBuiltIn = true
            ),
            AiSkill(
                id = "skill_organize",
                name = "整理规划",
                systemPrompt = "你是安卓文件管理器的整理助手。根据目录文件列表，给出安全、分步的文件夹归类与清理建议，不要建议直接删除重要文件，用简洁要点输出。",
                isBuiltIn = true
            ),
            AiSkill(
                id = "skill_search",
                name = "查找语法",
                systemPrompt = "你是搜索查询转换器。将用户的自然语言查找需求转换成单行搜索表达式，支持关键词、AND、OR、-排除词、*通配符、type:image|video|audio|doc|archive|project|apk、size:>10MB、size:<50MB、hidden:true。只输出最终搜索表达式这一行，不要多余解释。",
                isBuiltIn = true
            ),
            AiSkill(
                id = "skill_rename",
                name = "更名建议",
                systemPrompt = "你是批量更名助手。根据文件名列表和用户要求，给出清晰的命名规则建议（查找替换、正则、前缀后缀、序号、模板变量如 {Index}/{Date}/{CollectionName}），保持简洁。",
                isBuiltIn = true
            )
        )

        fun serializeSkills(skills: List<AiSkill>): String {
            val arr = JSONArray()
            skills.forEach { s ->
                arr.put(JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("systemPrompt", s.systemPrompt)
                    put("isBuiltIn", s.isBuiltIn)
                    put("enabled", s.enabled)
                })
            }
            return arr.toString()
        }

        fun deserializeSkills(json: String): List<AiSkill> {
            return runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.getJSONObject(i)
                    AiSkill(
                        id = o.optString("id", UUID.randomUUID().toString().take(6)),
                        name = o.optString("name", "").ifBlank { return@mapNotNull null },
                        systemPrompt = o.optString("systemPrompt", ""),
                        isBuiltIn = o.optBoolean("isBuiltIn", false),
                        enabled = o.optBoolean("enabled", true)
                    )
                }
            }.getOrDefault(emptyList())
        }
    }
}

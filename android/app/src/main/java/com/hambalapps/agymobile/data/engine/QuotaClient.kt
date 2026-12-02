package com.hambalapps.agymobile.data.engine

import com.hambalapps.agymobile.data.acp.ModelQuotaInfo
import com.hambalapps.agymobile.data.acp.QuotaBucketInfo
import com.hambalapps.agymobile.data.acp.QuotaSummaryResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Queries Antigravity / Google Cloud Code quota via `agy -p "/quota" --output-format json`
 * (including weekly + 5h buckets across all model groups) with direct HTTP fallback.
 */
class QuotaClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val effortSuffixRegex = Regex("-(minimal|low|medium|high|xhigh|max|none|tiered|sonar)$", RegexOption.IGNORE_CASE)

    suspend fun fetchQuota(engineManager: StandaloneEngineManager): QuotaSummaryResponse {
        val meta = readTokenMeta(File(engineManager.homeDir, ".gemini/antigravity-cli/antigravity-oauth-token"))
        if (engineManager.isAgyInstalled()) {
            val cliQuota = fetchQuotaViaCli(
                engineManager = engineManager,
                email = meta.first,
                authMethod = meta.second
            )
            if (cliQuota != null && cliQuota.ok) {
                return cliQuota
            }
        }
        return fetchQuota(engineManager.homeDir)
    }

    private suspend fun fetchQuotaViaCli(
        engineManager: StandaloneEngineManager,
        email: String?,
        authMethod: String?
    ): QuotaSummaryResponse? = withContext(Dispatchers.IO) {
        var proc: Process? = null
        try {
            val cmd = engineManager.buildAgyCommand(listOf("-p", "/quota", "--output-format", "json"))
            val pb = ProcessBuilder(cmd)
                .directory(engineManager.homeDir.also { it.mkdirs() })
                .redirectErrorStream(false)
            pb.environment().putAll(engineManager.buildChildEnvironment())
            val started = pb.start()
            proc = started

            val stdoutLines = coroutineScope {
                val stderrJob = launch {
                    runCatching {
                        started.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                            while (reader.readLine() != null) {
                                // Drain stderr so glog output cannot block the process.
                            }
                        }
                    }
                }
                val stdoutDef = async {
                    runCatching {
                        started.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                            reader.readLines()
                        }
                    }.getOrNull()
                }
                try {
                    val finished = runInterruptible { started.waitFor(20, TimeUnit.SECONDS) }
                    if (!finished) {
                        runCatching { started.destroyForcibly() }
                        return@coroutineScope null
                    }
                    stdoutDef.await()
                } finally {
                    if (started.isAlive) runCatching { started.destroyForcibly() }
                    stderrJob.cancel()
                }
            } ?: return@withContext null

            val jsonLine = stdoutLines
                .asReversed()
                .map { it.trim() }
                .firstOrNull { it.startsWith("{") && it.endsWith("}") }
                ?: return@withContext null

            parseCliQuotaJson(jsonLine, email = email, authMethod = authMethod)
                ?.takeIf { it.ok }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            proc?.let { p ->
                if (p.isAlive) runCatching { p.destroyForcibly() }
            }
        }
    }

    private suspend fun readTokenMeta(tokenFile: File): Pair<String?, String?> = withContext(Dispatchers.IO) {
        if (!tokenFile.exists()) return@withContext null to null
        runCatching {
            val outer = JSONObject(tokenFile.readText())
            val email = outer.optString("id_token_email").takeIf { it.isNotBlank() }
            val authMethod = outer.optString("auth_method").takeIf { it.isNotBlank() }
            email to authMethod
        }.getOrDefault(null to null)
    }

    suspend fun fetchQuota(homeDir: File): QuotaSummaryResponse = withContext(Dispatchers.IO) {
        try {
            val tokenFile = File(homeDir, ".gemini/antigravity-cli/antigravity-oauth-token")
            if (!tokenFile.exists()) {
                return@withContext QuotaSummaryResponse(
                    ok = false,
                    error = "Not signed in yet — authenticate with Google to see model quotas."
                )
            }

            val outer = JSONObject(tokenFile.readText())
            val email = outer.optString("id_token_email").takeIf { it.isNotBlank() }
            val authMethod = outer.optString("auth_method").takeIf { it.isNotBlank() }
            val tokObj = when (val rawTok = outer.opt("token")) {
                is JSONObject -> rawTok
                is String -> JSONObject(rawTok)
                else -> null
            }
            val accessToken = tokObj?.optString("access_token").orEmpty()
            if (accessToken.isBlank()) {
                return@withContext QuotaSummaryResponse(
                    ok = false,
                    email = email,
                    authMethod = authMethod,
                    error = "No access token found. Sign in to Antigravity first."
                )
            }

            coroutineScope {
                val modelsDef = async { postEndpoint("fetchAvailableModels", accessToken) }
                val summaryDef = async { postEndpoint("retrieveUserQuotaSummary", accessToken) }
                val modelsResp = modelsDef.await()
                val summaryResp = summaryDef.await()

                if (modelsResp.first == 401 || summaryResp.first == 401) {
                    return@coroutineScope QuotaSummaryResponse(
                        ok = false,
                        email = email,
                        authMethod = authMethod,
                        error = "OAuth token expired (HTTP 401). Start or send a message to refresh."
                    )
                }
                if (modelsResp.first == 403 && summaryResp.first == 403) {
                    return@coroutineScope QuotaSummaryResponse(
                        ok = false,
                        email = email,
                        authMethod = authMethod,
                        error = "Quota endpoint returned HTTP 403 (check network/VPN access)."
                    )
                }

                val modelsJson = modelsResp.second?.let { runCatching { JSONObject(it) }.getOrNull() }
                val summaryJson = summaryResp.second?.let { runCatching { JSONObject(it) }.getOrNull() }
                val errorMsg = if (modelsJson == null && summaryJson == null) {
                    "Quota HTTP ${modelsResp.first}/${summaryResp.first}"
                } else null

                parseQuotaPayloads(
                    modelsJson = modelsJson,
                    summaryJson = summaryJson,
                    email = email,
                    authMethod = authMethod,
                    error = errorMsg
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (err: Throwable) {
            QuotaSummaryResponse(
                ok = false,
                error = err.message ?: "Failed to load quota"
            )
        }
    }

    private fun postEndpoint(endpoint: String, accessToken: String): Pair<Int, String?> {
        return runCatching {
            val req = Request.Builder()
                .url("https://daily-cloudcode-pa.googleapis.com/v1internal:$endpoint")
                .header("Authorization", "Bearer $accessToken")
                .header("Content-Type", "application/json")
                .header("User-Agent", "antigravity")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string()
                resp.code to if (resp.isSuccessful) body else null
            }
        }.getOrElse { 0 to null }
    }

    internal fun parseQuotaPayloads(
        modelsJson: JSONObject?,
        summaryJson: JSONObject?,
        email: String? = null,
        authMethod: String? = null,
        error: String? = null
    ): QuotaSummaryResponse {
        val bucketMap = LinkedHashMap<String, QuotaBucketInfo>()

        fun addBuckets(arr: JSONArray?, groupName: String? = null, groupDescription: String? = null) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val bucketId = obj.optString("bucketId").ifBlank { obj.optString("displayName") }
                val displayName = obj.optString("displayName").ifBlank { bucketId }
                if (bucketId.isBlank() && displayName.isBlank()) continue
                if (bucketMap.containsKey(bucketId)) continue

                val disabled = obj.optBoolean("disabled", false)
                val resetTime = sanitizeResetTime(obj.optString("resetTime"))
                val rawFrac = obj.optDouble("remainingFraction", Double.NaN)
                val remainingFraction = when {
                    !rawFrac.isNaN() -> rawFrac
                    resetTime != null && !disabled -> 0.0
                    else -> null
                }
                val rawAmt = obj.optDouble("remainingAmount", Double.NaN)
                val remainingAmount = if (!rawAmt.isNaN()) rawAmt else null

                bucketMap[bucketId] = QuotaBucketInfo(
                    bucketId = bucketId,
                    displayName = displayName,
                    description = obj.optString("description").takeIf { it.isNotBlank() },
                    window = obj.optString("window").takeIf { it.isNotBlank() },
                    groupName = groupName ?: obj.optString("groupName").takeIf { it.isNotBlank() },
                    groupDescription = groupDescription ?: obj.optString("groupDescription").takeIf { it.isNotBlank() },
                    remainingFraction = remainingFraction,
                    remainingAmount = remainingAmount,
                    resetTime = resetTime,
                    disabled = disabled
                )
            }
        }

        if (summaryJson != null) {
            addBuckets(summaryJson.optJSONArray("buckets"))
            val groups = summaryJson.optJSONArray("groups")
            if (groups != null) {
                for (i in 0 until groups.length()) {
                    val grp = groups.optJSONObject(i) ?: continue
                    val groupName = grp.optString("displayName").ifBlank { grp.optString("name") }.takeIf { it.isNotBlank() }
                    val groupDescription = grp.optString("description").takeIf { it.isNotBlank() }
                    addBuckets(grp.optJSONArray("buckets"), groupName = groupName, groupDescription = groupDescription)
                }
            }
        }

        val allBuckets = bucketMap.values.toList()
        val geminiWeekly = allBuckets.firstOrNull { isGeminiBucket(it) && isWeeklyBucket(it) }
        val threePWeekly = allBuckets.firstOrNull { isThreePBucket(it) && isWeeklyBucket(it) }
        val threeP5h = allBuckets.firstOrNull { isThreePBucket(it) && isFiveHourBucket(it) }

        val modelsMap = LinkedHashMap<String, ModelQuotaInfo>()
        val rawModels = modelsJson?.optJSONObject("models")
        if (rawModels != null) {
            val keys = rawModels.keys()
            while (keys.hasNext()) {
                val modelKey = keys.next()
                val details = rawModels.optJSONObject(modelKey) ?: continue
                val disabled = details.optBoolean("disabled", false)
                val quotaObj = details.optJSONObject("quotaInfo")
                val beyondObj = details.optJSONObject("beyondModelInfo")
                val resetTime = sanitizeResetTime(quotaObj?.optString("resetTime"))
                val rawFrac = quotaObj?.optDouble("remainingFraction", Double.NaN) ?: Double.NaN
                val remainingFraction = when {
                    !rawFrac.isNaN() -> rawFrac
                    quotaObj != null && resetTime != null && !disabled -> 0.0
                    else -> null
                }

                val lower = modelKey.lowercase()
                val weeklyBucket = when {
                    lower.startsWith("gemini") -> geminiWeekly
                    lower.startsWith("claude") || lower.startsWith("gpt") -> threePWeekly
                    else -> null
                }

                val entry = ModelQuotaInfo(
                    modelId = modelKey,
                    displayName = details.optString("displayName").takeIf { it.isNotBlank() },
                    remainingFraction = remainingFraction,
                    resetTime = resetTime,
                    weeklyRemainingFraction = weeklyBucket?.remainingFraction,
                    weeklyResetTime = weeklyBucket?.resetTime,
                    quotaBucketName = beyondObj?.optString("quotaBucketName")?.takeIf { it.isNotBlank() },
                    disabled = disabled
                )
                modelsMap[modelKey] = entry
                modelsMap.putIfAbsent(lower, entry)
                val baseFamily = effortSuffixRegex.replace(lower, "")
                if (baseFamily.isNotBlank()) {
                    modelsMap.putIfAbsent(baseFamily, entry)
                }
            }
        }

        val tieredObj = modelsJson?.optJSONObject("tieredModelIds")
        val preferredTierIds = buildList {
            tieredObj?.optJSONArray("pro")?.let { arr ->
                for (i in 0 until arr.length()) add(arr.optString(i))
            }
            tieredObj?.optJSONArray("flash")?.let { arr ->
                for (i in 0 until arr.length()) add(arr.optString(i))
            }
            add("gemini-3.8-flash-tiered")
            add("gemini-4-hydrogen-sonar")
            add("gemini-3-flash")
            add("gemini-2.5-pro")
        }
        val geminiPoolEntry = preferredTierIds
            .mapNotNull { modelsMap[it] }
            .firstOrNull { it.remainingFraction != null }
            ?: modelsMap.values.firstOrNull {
                it.modelId.startsWith("gemini-", ignoreCase = true) && it.remainingFraction != null
            }

        if (geminiPoolEntry != null) {
            modelsMap["__gemini_pool__"] = geminiPoolEntry.copy(
                weeklyRemainingFraction = geminiPoolEntry.weeklyRemainingFraction ?: geminiWeekly?.remainingFraction,
                weeklyResetTime = geminiPoolEntry.weeklyResetTime ?: geminiWeekly?.resetTime
            )
            val hasGemini5hBucket = allBuckets.any {
                it.bucketId.equals("gemini-models", ignoreCase = true) ||
                    it.bucketId.equals("gemini-5h", ignoreCase = true) ||
                    (it.groupName.equals("Gemini Models", ignoreCase = true) && isFiveHourBucket(it))
            }
            if (!hasGemini5hBucket && !bucketMap.containsKey("gemini-models")) {
                bucketMap["gemini-models"] = QuotaBucketInfo(
                    bucketId = "gemini-models",
                    displayName = "Five Hour Limit Remaining",
                    window = "5h",
                    groupName = "Gemini Models",
                    remainingFraction = geminiPoolEntry.remainingFraction,
                    resetTime = geminiPoolEntry.resetTime,
                    disabled = geminiPoolEntry.disabled
                )
            }
        }

        if (threeP5h != null || threePWeekly != null) {
            val refBucket = (threeP5h ?: threePWeekly)!!
            modelsMap["__3p_pool__"] = ModelQuotaInfo(
                modelId = refBucket.bucketId,
                displayName = refBucket.groupName ?: "Claude and GPT models",
                remainingFraction = threeP5h?.remainingFraction,
                resetTime = threeP5h?.resetTime,
                weeklyRemainingFraction = threePWeekly?.remainingFraction,
                weeklyResetTime = threePWeekly?.resetTime,
                quotaBucketName = refBucket.groupName,
                disabled = (threeP5h?.disabled == true) && (threePWeekly?.disabled == true)
            )
        }

        val buckets = bucketMap.values.toList()
        return QuotaSummaryResponse(
            ok = error == null && (buckets.isNotEmpty() || modelsMap.isNotEmpty()),
            email = email,
            authMethod = authMethod,
            description = summaryJson?.optString("description")?.takeIf { it.isNotBlank() },
            buckets = buckets,
            models = modelsMap,
            error = error
        )
    }

    companion object {
        private val cliJson = Json { ignoreUnknownKeys = true }

        private fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
        private fun JsonElement?.asArr(): JsonArray? = this as? JsonArray
        private fun JsonElement?.asPrim(): JsonPrimitive? = this as? JsonPrimitive

        internal fun sanitizeResetTime(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val instant = runCatching { Instant.parse(trimmed) }.getOrNull() ?: return null
            return if (instant.epochSecond > 0L) trimmed else null
        }

        private fun isWeeklyBucket(bucket: QuotaBucketInfo): Boolean =
            bucket.window.equals("weekly", ignoreCase = true) ||
                bucket.bucketId.contains("weekly", ignoreCase = true)

        private fun isFiveHourBucket(bucket: QuotaBucketInfo): Boolean =
            bucket.window.equals("5h", ignoreCase = true) ||
                bucket.bucketId.contains("5h", ignoreCase = true)

        private fun isGeminiBucket(bucket: QuotaBucketInfo): Boolean =
            bucket.bucketId.startsWith("gemini", ignoreCase = true) ||
                bucket.groupName.orEmpty().contains("gemini", ignoreCase = true)

        private fun isThreePBucket(bucket: QuotaBucketInfo): Boolean {
            val hint = "${bucket.bucketId} ${bucket.groupName.orEmpty()}".lowercase()
            return hint.contains("3p") || hint.contains("claude") || hint.contains("gpt")
        }

        private fun parseGroupModelNames(groupDescription: String?): List<String> {
            if (groupDescription.isNullOrBlank()) return emptyList()
            val marker = "models within this group:"
            val idx = groupDescription.lowercase().indexOf(marker)
            if (idx < 0) return emptyList()
            return groupDescription.substring(idx + marker.length)
                .split(",")
                .map { it.trim().removeSuffix(".") }
                .filter { it.isNotEmpty() }
        }

        private fun parseCliBucket(
            obj: JsonObject,
            groupName: String?,
            groupDescription: String?
        ): QuotaBucketInfo? {
            val bucketId = (obj["id"] ?: obj["bucketId"]).asPrim()?.contentOrNull.orEmpty()
            val displayName = (obj["name"] ?: obj["displayName"]).asPrim()?.contentOrNull ?: bucketId
            if (bucketId.isBlank() && displayName.isBlank()) return null

            val disabled = obj["disabled"].asPrim()?.booleanOrNull ?: false
            val resetTime = sanitizeResetTime((obj["reset_time"] ?: obj["resetTime"]).asPrim()?.contentOrNull)
            val rawFrac = (obj["remaining_fraction"] ?: obj["remainingFraction"]).asPrim()?.doubleOrNull
            val remainingFraction = when {
                rawFrac != null && !rawFrac.isNaN() -> rawFrac
                resetTime != null && !disabled -> 0.0
                else -> null
            }
            val remainingAmount = (obj["remaining_amount"] ?: obj["remainingAmount"]).asPrim()?.doubleOrNull

            return QuotaBucketInfo(
                bucketId = bucketId.ifBlank { displayName },
                displayName = displayName.ifBlank { bucketId },
                description = obj["description"].asPrim()?.contentOrNull?.takeIf { it.isNotBlank() },
                window = obj["window"].asPrim()?.contentOrNull?.takeIf { it.isNotBlank() },
                groupName = groupName ?: obj["groupName"].asPrim()?.contentOrNull?.takeIf { it.isNotBlank() },
                groupDescription = groupDescription ?: obj["groupDescription"].asPrim()?.contentOrNull?.takeIf { it.isNotBlank() },
                remainingFraction = remainingFraction,
                remainingAmount = remainingAmount,
                resetTime = resetTime,
                disabled = disabled
            )
        }

        /**
         * Parses `agy -p "/quota" --output-format json` stdout into a [QuotaSummaryResponse]
         * using kotlinx.serialization so it runs cleanly in JVM unit tests without org.json stubs.
         */
        internal fun parseCliQuotaJson(
            rawJson: String,
            email: String? = null,
            authMethod: String? = null
        ): QuotaSummaryResponse? {
            val root = runCatching { cliJson.parseToJsonElement(rawJson) }.getOrNull().asObj()
                ?: return null
            if (root["status"].asPrim()?.contentOrNull.equals("ERROR", ignoreCase = true)) {
                return null
            }
            val data = root["command"].asObj()?.get("data").asObj() ?: root
            val hasGroups = data["groups"].asArr() != null
            val hasBuckets = data["buckets"].asArr() != null
            if (!hasGroups && !hasBuckets) return null

            val bucketMap = LinkedHashMap<String, QuotaBucketInfo>()
            val modelsMap = LinkedHashMap<String, ModelQuotaInfo>()

            fun recordGroupPool(
                groupBuckets: List<QuotaBucketInfo>,
                groupName: String?,
                groupDescription: String?
            ) {
                if (groupBuckets.isEmpty()) return
                val fiveHour = groupBuckets.firstOrNull { isFiveHourBucket(it) }
                    ?: groupBuckets.firstOrNull { !isWeeklyBucket(it) }
                val weekly = groupBuckets.firstOrNull { isWeeklyBucket(it) }
                val poolEntry = ModelQuotaInfo(
                    modelId = (fiveHour ?: weekly ?: groupBuckets.first()).bucketId,
                    displayName = groupName,
                    remainingFraction = fiveHour?.remainingFraction,
                    resetTime = fiveHour?.resetTime,
                    weeklyRemainingFraction = weekly?.remainingFraction,
                    weeklyResetTime = weekly?.resetTime,
                    quotaBucketName = groupName,
                    disabled = groupBuckets.all { it.disabled }
                )

                val hint = "${groupName.orEmpty()} ${groupBuckets.joinToString(" ") { it.bucketId }}".lowercase()
                if (hint.contains("gemini")) {
                    modelsMap["__gemini_pool__"] = poolEntry
                }
                if (hint.contains("claude") || hint.contains("gpt") || hint.contains("3p")) {
                    modelsMap["__3p_pool__"] = poolEntry
                }
                for (modelName in parseGroupModelNames(groupDescription)) {
                    modelsMap[modelName.lowercase()] = poolEntry.copy(displayName = modelName)
                }
            }

            data["buckets"].asArr()?.forEach { elem ->
                val obj = elem.asObj() ?: return@forEach
                val parsed = parseCliBucket(obj, groupName = null, groupDescription = null) ?: return@forEach
                bucketMap.putIfAbsent(parsed.bucketId, parsed)
            }

            data["groups"].asArr()?.forEach { elem ->
                val grp = elem.asObj() ?: return@forEach
                val groupName = (grp["name"] ?: grp["displayName"]).asPrim()?.contentOrNull?.takeIf { it.isNotBlank() }
                val groupDescription = grp["description"].asPrim()?.contentOrNull?.takeIf { it.isNotBlank() }
                val groupBuckets = mutableListOf<QuotaBucketInfo>()
                grp["buckets"].asArr()?.forEach { bElem ->
                    val bObj = bElem.asObj() ?: return@forEach
                    val parsed = parseCliBucket(bObj, groupName = groupName, groupDescription = groupDescription)
                        ?: return@forEach
                    groupBuckets.add(parsed)
                    bucketMap.putIfAbsent(parsed.bucketId, parsed)
                }
                recordGroupPool(groupBuckets, groupName, groupDescription)
            }

            val buckets = bucketMap.values.toList()
            if (buckets.isEmpty()) return null

            return QuotaSummaryResponse(
                ok = true,
                email = email,
                authMethod = authMethod,
                description = data["description"].asPrim()?.contentOrNull?.takeIf { it.isNotBlank() },
                buckets = buckets,
                models = modelsMap,
                error = null
            )
        }
    }
}

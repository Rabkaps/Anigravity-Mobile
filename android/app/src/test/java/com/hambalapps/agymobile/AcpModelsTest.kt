package com.hambalapps.agymobile

import com.hambalapps.agymobile.data.acp.AcpConfigChoice
import com.hambalapps.agymobile.data.acp.AcpConfigOption
import com.hambalapps.agymobile.data.acp.AcpParser
import com.hambalapps.agymobile.data.acp.AcpSessionEvent
import com.hambalapps.agymobile.data.acp.QuotaSummaryResponse
import com.hambalapps.agymobile.data.engine.QuotaClient
import com.hambalapps.agymobile.ui.chat.ChatUiState
import com.hambalapps.agymobile.ui.chat.OrchestratorConfig
import com.hambalapps.agymobile.ui.chat.OrchestratorModels
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcpModelsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parseInitializeResult_readsCapabilitiesAndAuthMethods() {
        val raw = """
            {
              "protocolVersion": 1,
              "agentInfo": { "name": "antigravity", "title": "Antigravity ACP Server", "version": "1.5.14" },
              "agentCapabilities": {
                "loadSession": true,
                "sessionCapabilities": { "list": {}, "resume": {} },
                "auth": { "logout": {} }
              },
              "authMethods": [
                { "id": "oauth-personal", "name": "Log in with Google", "description": "Personal account" },
                { "id": "terminal-login", "name": "Log in from terminal", "type": "terminal", "args": ["acp", "--login"] }
              ]
            }
        """.trimIndent()

        val res = AcpParser.parseInitializeResult(json.parseToJsonElement(raw))
        assertEquals("Antigravity ACP Server", res.agentName)
        assertTrue(res.supportsLoadSession)
        assertTrue(res.supportsSessionList)
        assertTrue(res.supportsLogout)
        assertEquals(2, res.authMethods.size)
        assertEquals("terminal", res.authMethods[1].type)
        assertEquals(listOf("acp", "--login"), res.authMethods[1].args)
    }

    @Test
    fun parseSessionSetupResult_readsDynamicConfigOptions() {
        val raw = """
            {
              "sessionId": "sess-xyz",
              "configOptions": [
                {
                  "id": "model",
                  "name": "Model",
                  "category": "model",
                  "type": "select",
                  "currentValue": "g-flash",
                  "options": [
                    { "value": "g-flash", "name": "Gemini Flash", "description": "Fast" },
                    { "value": "g-pro", "name": "Gemini Pro", "description": "Deep" }
                  ]
                },
                {
                  "id": "thought_level",
                  "name": "Thinking Level",
                  "category": "thought_level",
                  "type": "select",
                  "currentValue": "high",
                  "options": [
                    { "value": "low", "name": "Low" },
                    { "value": "medium", "name": "Medium" },
                    { "value": "high", "name": "High" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val setup = AcpParser.parseSessionSetupResult(json.parseToJsonElement(raw))
        assertEquals("sess-xyz", setup.sessionId)
        assertEquals(2, setup.configOptions.size)
        assertEquals("Gemini Flash", setup.configOptions[0].currentDisplayLabel())
        assertEquals(3, setup.configOptions[1].options.size)
    }

    @Test
    fun parseSessionList_parsesRealAcpSessions() {
        val raw = """
            {
              "sessions": [
                { "sessionId": "s1", "cwd": "/tmp/app", "title": "Fix auth", "updatedAt": "2026-11-22T12:00:00Z" }
              ]
            }
        """.trimIndent()
        val list = AcpParser.parseSessionList(json.parseToJsonElement(raw))
        assertEquals(1, list.size)
        assertEquals("s1", list[0].id)
        assertEquals("Fix auth", list[0].title)
    }

    @Test
    fun parseSessionUpdate_extractsAgentMessageChunk() {
        val raw = """
            {
              "sessionId": "sess-1",
              "update": {
                "sessionUpdate": "agent_message_chunk",
                "content": { "type": "text", "text": "Hello from agy" }
              }
            }
        """.trimIndent()
        val obj = json.parseToJsonElement(raw).jsonObject
        val event = AcpParser.parseSessionUpdate(obj)

        assertTrue(event is AcpSessionEvent.AgentMessageChunk)
        val chunk = event as AcpSessionEvent.AgentMessageChunk
        assertEquals("sess-1", chunk.sessionId)
        assertEquals("Hello from agy", chunk.text)
    }

    @Test
    fun parseSessionUpdate_extractsUserMessageChunkAndSubagentUpdate() {
        val userRaw = """
            {
              "sessionId": "sess-1",
              "update": {
                "sessionUpdate": "user_message_chunk",
                "content": { "type": "text", "text": "Replay prompt" }
              }
            }
        """.trimIndent()
        val userEvent = AcpParser.parseSessionUpdate(json.parseToJsonElement(userRaw).jsonObject)
        assertTrue(userEvent is AcpSessionEvent.UserMessageChunk)
        assertEquals("Replay prompt", (userEvent as AcpSessionEvent.UserMessageChunk).text)

        val subRaw = """
            {
              "sessionId": "sess-1",
              "update": {
                "sessionUpdate": "subagent_update",
                "sessionId": "sess_child_1",
                "title": "Test investigator",
                "description": "Investigates test failures",
                "state": { "state": "running" }
              }
            }
        """.trimIndent()
        val subEvent = AcpParser.parseSessionUpdate(json.parseToJsonElement(subRaw).jsonObject)
        assertTrue(subEvent is AcpSessionEvent.SubagentUpdate)
        val sub = (subEvent as AcpSessionEvent.SubagentUpdate).subagents.single()
        assertEquals("sess_child_1", sub.id)
        assertEquals("Test investigator", sub.name)
        assertEquals("running", sub.status)
    }

    @Test
    fun parseSessionUpdate_extractsScreenshotImageInToolCall() {
        val raw = """
            {
              "sessionId": "sess-1",
              "update": {
                "sessionUpdate": "tool_call_update",
                "toolCallId": "tc-99",
                "title": "android_screenshot",
                "kind": "other",
                "status": "completed",
                "content": [
                  {
                    "type": "content",
                    "content": { "type": "image", "data": "iVBORw0KGgo=", "mimeType": "image/png" }
                  }
                ]
              }
            }
        """.trimIndent()
        val obj = json.parseToJsonElement(raw).jsonObject
        val event = AcpParser.parseSessionUpdate(obj) as AcpSessionEvent.ToolCallEvent

        assertEquals("tc-99", event.toolCallId)
        assertEquals("completed", event.status)
        assertEquals("iVBORw0KGgo=", event.imageBase64)
    }

    @Test
    fun parsePermissionRequest_andBuildSelectedReply() {
        val raw = """
            {
              "sessionId": "sess-1",
              "toolCall": {
                "toolCallId": "tc-1",
                "title": "android_tap (500, 900)",
                "kind": "execute",
                "rawInput": { "x": 500, "y": 900 }
              },
              "options": [
                { "optionId": "allow_once", "name": "Allow Once", "kind": "allow_once" },
                { "optionId": "reject_once", "name": "Deny", "kind": "reject_once" }
              ]
            }
        """.trimIndent()
        val req = AcpParser.parsePermissionRequest(
            rpcId = JsonPrimitive(42),
            params = json.parseToJsonElement(raw).jsonObject
        )

        assertEquals("android_tap (500, 900)", req.title)
        assertEquals(2, req.options.size)

        val reply = AcpParser.buildPermissionResponse(req.rpcId, "allow_once")
        val outcome = reply["result"]!!.jsonObject["outcome"]!!.jsonObject
        assertEquals("selected", outcome["outcome"]!!.jsonPrimitive.content)
        assertEquals("allow_once", outcome["optionId"]!!.jsonPrimitive.content)
    }

    @Test
    fun quotaSummaryResponse_deserializesAndMatchesModelFamilies() {
        val raw = """
            {
              "ok": true,
              "email": "dev@example.com",
              "buckets": [
                {
                  "bucketId": "gemini-pro",
                  "displayName": "Gemini Pro",
                  "window": "5h",
                  "remainingFraction": 0.64,
                  "resetTime": "2026-11-23T14:00:00Z"
                }
              ],
              "models": {
                "gemini-4-argon-medium": {
                  "modelId": "gemini-4-argon-medium",
                  "displayName": "Gemini 4 Argon (Medium)",
                  "remainingFraction": 0.64,
                  "quotaBucketName": "Gemini Pro"
                },
                "gemini-4-argon": {
                  "modelId": "gemini-4-argon-medium",
                  "displayName": "Gemini 4 Argon (Medium)",
                  "remainingFraction": 0.64,
                  "quotaBucketName": "Gemini Pro"
                },
                "__gemini_pool__": {
                  "modelId": "gemini-3.8-flash-tiered",
                  "remainingFraction": 0.82
                }
              }
            }
        """.trimIndent()

        val summary = json.decodeFromString<QuotaSummaryResponse>(raw)
        val state = ChatUiState(quotaSummary = summary)

        val exact = state.quotaForModelChoice("gemini-4-argon-medium", "Gemini 4 Argon (Medium)")
        assertEquals(0.64, exact?.remainingFraction ?: -1.0, 0.001)

        val byFamily = state.quotaForModelChoice("gemini-4-argon-high", "Gemini 4 Argon (High)")
        assertEquals(0.64, byFamily?.remainingFraction ?: -1.0, 0.001)

        val geminiPoolFallback = state.quotaForModelChoice("gemini-4-neon", "Gemini 4 Neon")
        assertEquals(0.82, geminiPoolFallback?.remainingFraction ?: -1.0, 0.001)
    }

    @Test
    fun parseCliQuotaJson_parsesWeeklyAndFiveHourBucketsAndMatchesModels() {
        val raw = """
            {
              "conversation_id": "",
              "status": "SUCCESS",
              "command": {
                "name": "usage",
                "data": {
                  "description": "Within each group, models share a weekly limit and a 5-hour limit.",
                  "groups": [
                    {
                      "name": "Gemini Models",
                      "description": "Models within this group: Gemini 4 Neon, Gemini 4 Carbon, Gemini 4 Hydrogen, Orchestrator (Neon), Orchestrator (Carbon), Orchestrator (Argon)",
                      "buckets": [
                        {
                          "id": "gemini-weekly",
                          "name": "Weekly Limit Remaining",
                          "window": "weekly",
                          "remaining_fraction": 0.78,
                          "reset_time": "2026-12-08T06:37:51Z"
                        },
                        {
                          "id": "gemini-5h",
                          "name": "Five Hour Limit Remaining",
                          "window": "5h",
                          "remaining_fraction": 0.46,
                          "reset_time": "2026-12-02T12:09:32Z"
                        }
                      ]
                    },
                    {
                      "name": "Claude and GPT models",
                      "description": "Models within this group: Claude Opus 5.5, Claude Sonnet 5.5",
                      "buckets": [
                        {
                          "id": "3p-weekly",
                          "name": "Weekly Limit Remaining",
                          "window": "weekly",
                          "remaining_fraction": 1,
                          "reset_time": "1970-01-01T00:00:00Z"
                        },
                        {
                          "id": "3p-5h",
                          "name": "Five Hour Limit Remaining",
                          "window": "5h",
                          "remaining_fraction": 0.92,
                          "reset_time": "2026-12-02T14:00:00Z"
                        }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val summary = QuotaClient.parseCliQuotaJson(raw, email = "dev@example.com")
        assertNotNull(summary)
        summary!!
        assertTrue(summary.ok)
        assertEquals(4, summary.buckets.size)
        assertEquals("Gemini Models", summary.buckets[0].groupName)
        assertEquals("2026-12-08T06:37:51Z", summary.buckets[0].resetTime)
        assertNull(summary.buckets[2].resetTime)

        val state = ChatUiState(quotaSummary = summary)
        val orchQuota = state.quotaForModelChoice("gemini-pro-orchestrator-neon", "Orchestrator (Neon)")
        assertNotNull(orchQuota)
        assertEquals(0.46, orchQuota!!.remainingFraction ?: -1.0, 0.001)
        assertEquals(0.78, orchQuota.weeklyRemainingFraction ?: -1.0, 0.001)
        assertEquals("2026-12-08T06:37:51Z", orchQuota.weeklyResetTime)

        val claudeQuota = state.quotaForModelChoice("claude-opus-5-5", "Claude Opus 5.5")
        assertNotNull(claudeQuota)
        assertEquals(0.92, claudeQuota!!.remainingFraction ?: -1.0, 0.001)
        assertEquals(1.0, claudeQuota.weeklyRemainingFraction ?: -1.0, 0.001)
        assertNull(claudeQuota.weeklyResetTime)
    }

    @Test
    fun parseSessionSetupResult_preservesAvailableModelIdsAlongsideConfigOptions() {
        val raw = """
            {
              "sessionId": "sess-orch",
              "models": {
                "currentModelId": "gemini-pro-orchestrator-neon",
                "availableModels": [
                  { "modelId": "gemini-4-neon-low", "name": "Gemini 4 Neon (Low)" },
                  { "modelId": "gemini-4-neon-medium", "name": "Gemini 4 Neon (Medium)" },
                  { "modelId": "gemini-4-neon-high", "name": "Gemini 4 Neon (High)" },
                  { "modelId": "gemini-4-neon-xhigh", "name": "Gemini 4 Neon (XHigh)" },
                  { "modelId": "gemini-4-hydrogen-high", "name": "Gemini 4 Hydrogen (High)" },
                  { "modelId": "gemini-pro-orchestrator-neon", "name": "Orchestrator (Neon)" }
                ]
              },
              "configOptions": [
                {
                  "id": "model",
                  "name": "Model",
                  "category": "model",
                  "type": "select",
                  "currentValue": "gemini-pro-orchestrator-neon",
                  "options": [
                    { "value": "gemini-4-neon", "name": "Gemini 4 Neon" },
                    { "value": "gemini-pro-orchestrator-neon", "name": "Orchestrator (Neon)" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val setup = AcpParser.parseSessionSetupResult(json.parseToJsonElement(raw))
        assertEquals("sess-orch", setup.sessionId)
        assertEquals(1, setup.configOptions.size)
        assertEquals(6, setup.availableModelIds.size)
        assertTrue("gemini-4-neon-xhigh" in setup.availableModelIds)
    }

    @Test
    fun orchestratorModels_resolvesEffortsDefaultsAndSettingsJson() {
        assertTrue(OrchestratorModels.isOrchestratorModel("gemini-pro-orchestrator-neon"))
        assertTrue(OrchestratorModels.isOrchestratorModel("gemini-pro-orchestrator"))
        assertFalse(OrchestratorModels.isOrchestratorModel("gemini-4-neon"))

        assertEquals("gemini-4-neon", OrchestratorModels.defaultPlannerFamilyFor("gemini-pro-orchestrator-neon"))
        assertEquals("gemini-4-carbon", OrchestratorModels.defaultPlannerFamilyFor("gemini-pro-orchestrator"))
        assertEquals("gemini-4-argon", OrchestratorModels.defaultPlannerFamilyFor("gemini-pro-orchestrator-argon"))
        assertEquals("gemini-4-hydrogen", OrchestratorModels.defaultExecutorFamily())

        val (family, effort) = OrchestratorModels.splitModelAndEffort("gemini-4-neon-xhigh")
        assertEquals("gemini-4-neon", family)
        assertEquals("xhigh", effort)

        val (plainFamily, defaultEffort) = OrchestratorModels.splitModelAndEffort("gemini-4-carbon")
        assertEquals("gemini-4-carbon", plainFamily)
        assertEquals("high", defaultEffort)

        val available = listOf(
            "gemini-4-neon-low",
            "gemini-4-neon-medium",
            "gemini-4-neon-high",
            "gemini-4-neon-xhigh",
            "gemini-4-carbon-low",
            "gemini-4-carbon-medium",
            "gemini-4-carbon-high"
        )
        val neonEfforts = OrchestratorModels.effortsForFamily("gemini-4-neon", available)
        assertEquals(listOf("low", "medium", "high", "xhigh"), neonEfforts.map { it.value })
        val carbonEfforts = OrchestratorModels.effortsForFamily("gemini-4-carbon", available)
        assertEquals(listOf("low", "medium", "high"), carbonEfforts.map { it.value })
        assertEquals("high", OrchestratorModels.clampEffort("xhigh", carbonEfforts))

        val parsedCfg = OrchestratorModels.parseOrchestratorConfig(
            """{"agentMode":"auto","orchestrator":{"planner":"gemini-4-neon-medium","executor":"gemini-4-hydrogen-low"}}"""
        )
        assertEquals("gemini-4-neon-medium", parsedCfg.plannerModelId)
        assertEquals("gemini-4-hydrogen-low", parsedCfg.executorModelId)

        val state = ChatUiState(
            configOptions = listOf(
                AcpConfigOption(
                    id = "model",
                    name = "Model",
                    category = "model",
                    currentValue = "gemini-pro-orchestrator-neon",
                    options = listOf(
                        AcpConfigChoice("gemini-4-neon", "Gemini 4 Neon"),
                        AcpConfigChoice("gemini-4-hydrogen", "Gemini 4 Hydrogen"),
                        AcpConfigChoice("gemini-pro-orchestrator-neon", "Orchestrator (Neon)")
                    )
                )
            ),
            availableModelIds = available,
            orchestratorConfig = OrchestratorConfig(
                plannerModelId = "gemini-4-neon-xhigh",
                executorModelId = "gemini-4-hydrogen-medium"
            )
        )
        assertTrue(state.isOrchestratorSelected)
        assertEquals("gemini-4-neon", state.activeOrchestratorPlannerFamily)
        assertEquals("xhigh", state.activeOrchestratorPlannerEffort)
        assertEquals("Extra", state.activeEffortLabel)
        assertEquals("gemini-4-hydrogen", state.activeOrchestratorExecutorFamily)
        assertEquals("medium", state.activeOrchestratorExecutorEffort)
    }
}

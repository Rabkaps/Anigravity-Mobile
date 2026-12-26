package com.hambalapps.agymobile

import com.hambalapps.agymobile.data.engine.AgentPrompts
import com.hambalapps.agymobile.data.engine.DevicePromptContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPromptsTest {

    private fun baseContext(
        privilegeLevel: String,
        shizukuBinderAlive: Boolean = false,
        artemisReady: Boolean = true,
        hasAndroidSdk: Boolean = false
    ) = DevicePromptContext(
        appVersion = "2.1.0-beta.3",
        androidRelease = "15",
        sdkInt = 35,
        manufacturer = "Samsung",
        model = "SM-S928B",
        abi = "arm64-v8a",
        privilegeLevel = privilegeLevel,
        shizukuBinderAlive = shizukuBinderAlive,
        artemisReady = artemisReady,
        hasAndroidSdk = hasAndroidSdk,
        javaHomePath = if (hasAndroidSdk) "/data/usr/lib/jvm/java-17" else null,
        androidSdkPath = "/data/usr/share/android-sdk",
        usrPath = "/data/usr",
        homePath = "/data/home",
        installedTools = listOf("bash", "git", "node", "rish", "agy-pkg")
    )

    @Test
    fun devicePrompt_shizukuWithArtemis_hasNoContradictionsAndIncludesUid2000Guidance() {
        val prompt = AgentPrompts.buildDeviceEnvironmentPrompt(
            baseContext(privilegeLevel = "shizuku", artemisReady = true)
        )
        assertTrue(prompt.contains("rish -c '...'"))
        assertTrue(prompt.contains("uid=2000"))
        assertTrue(prompt.contains("pm install -r -S"))
        assertTrue(prompt.contains("dumpsys ... | head -n 80"))
        assertTrue(prompt.contains("--user 0"))
        assertTrue(prompt.contains("android-control"))
        assertTrue(prompt.contains("UNTRUSTED DATA"))
        assertTrue(prompt.contains("Hard Privilege Firewall"))
        assertTrue(prompt.contains("Destructive-Action Confirmation"))
        assertFalse(
            "Must not recommend rish screencap while banning screencap for UI control",
            prompt.contains("rish -c \"screencap")
        )
    }

    @Test
    fun devicePrompt_rootWithArtemis_includesRootCapabilitiesAndSafetyGates() {
        val prompt = AgentPrompts.buildDeviceEnvironmentPrompt(
            baseContext(privilegeLevel = "root", artemisReady = true)
        )
        assertTrue(prompt.contains("su -c '...'"))
        assertTrue(prompt.contains("uid=0"))
        assertTrue(prompt.contains("/data/data/"))
        assertTrue(prompt.contains("su -mm -c '...'"))
        assertTrue(prompt.contains("Magisk/KernelSU"))
        assertTrue(prompt.contains("android-control"))
        assertTrue(prompt.contains("Destructive-Action Confirmation"))
        assertTrue(prompt.contains("Hard Privilege Firewall"))
        assertFalse(prompt.contains("rish -c \"screencap"))
    }

    @Test
    fun devicePrompt_noneWithAndWithoutBinderAlive_reportsAccurateSandboxState() {
        val binderAlivePrompt = AgentPrompts.buildDeviceEnvironmentPrompt(
            baseContext(privilegeLevel = "none", shizukuBinderAlive = true, artemisReady = true)
        )
        assertTrue(binderAlivePrompt.contains("Unavailable (unprivileged app sandbox)"))
        assertTrue(binderAlivePrompt.contains("Shizuku is running, but permission is not granted"))

        val noBinderPrompt = AgentPrompts.buildDeviceEnvironmentPrompt(
            baseContext(privilegeLevel = "none", shizukuBinderAlive = false, artemisReady = true)
        )
        assertTrue(noBinderPrompt.contains("No root or active Shizuku detected"))
        assertFalse(noBinderPrompt.contains("su -mm -c"))
    }

    @Test
    fun devicePrompt_unknownPrivilegeAndArtemisDisabled_handlesGracefully() {
        val prompt = AgentPrompts.buildDeviceEnvironmentPrompt(
            baseContext(privilegeLevel = "unknown", artemisReady = false)
        )
        assertTrue(prompt.contains("detected per session"))
        assertTrue(prompt.contains("Shell reliability rules"))
        assertTrue(prompt.contains("Not enabled yet"))
        assertTrue(prompt.contains("Privileged OS shell commands"))
    }

    @Test
    fun fastHudPrompt_isPrivilegeAwareAndExcludesCodingToolchainBloat() {
        val rootHud = AgentPrompts.buildFastHudSystemPrompt("root", artemisReady = true)
        assertTrue(rootHud.contains("su -c '...'"))
        assertTrue(rootHud.contains("uid=0"))
        assertTrue(rootHud.contains("NEVER use su/input/uiautomator/screencap"))
        assertTrue(rootHud.contains("UNTRUSTED DATA"))
        assertTrue(rootHud.contains("{ paused: true }"))
        assertFalse(rootHud.contains("JAVA_HOME"))
        assertFalse(rootHud.contains("agy-pkg"))

        val shizukuHud = AgentPrompts.buildFastHudSystemPrompt("shizuku", artemisReady = true)
        assertTrue(shizukuHud.contains("rish -c '...'"))
        assertTrue(shizukuHud.contains("uid=2000"))
        assertTrue(shizukuHud.contains("NEVER use rish/input/uiautomator/screencap"))
        assertFalse(shizukuHud.contains("JAVA_HOME"))
        assertFalse(shizukuHud.contains("agy-pkg"))

        val sandboxHud = AgentPrompts.buildFastHudSystemPrompt("none", artemisReady = true)
        assertTrue(sandboxHud.contains("use android-control MCP tools only"))
        assertFalse(sandboxHud.contains("use run_command with su -c"))
        assertFalse(sandboxHud.contains("use run_command with rish -c"))
        assertTrue(sandboxHud.contains("UNTRUSTED DATA"))
        assertTrue(sandboxHud.contains("{ paused: true }"))
    }

    @Test
    fun liveStepInstruction_addsSoftNoteOnlyAfterRepeatedUnchangedSteps() {
        val step1 = AgentPrompts.buildLiveStepInstruction(
            step = 1,
            maxSteps = 20,
            goal = "Open Wi-Fi",
            unchangedStreak = 0
        )
        assertTrue(step1.contains("Live Step 1/20"))
        assertTrue(step1.contains("CONTINUE:"))
        assertTrue(step1.contains("DONE:"))
        assertFalse(step1.contains("[Note:"))

        val step2Single = AgentPrompts.buildLiveStepInstruction(
            step = 2,
            maxSteps = 20,
            goal = "Open Wi-Fi",
            unchangedStreak = 1
        )
        assertTrue(step2Single.contains("Live Step 2/20"))
        assertFalse(step2Single.contains("[Note:"))

        val step3Repeated = AgentPrompts.buildLiveStepInstruction(
            step = 3,
            maxSteps = 20,
            goal = "Open Wi-Fi",
            unchangedStreak = 2
        )
        assertTrue(step3Repeated.contains("[Note:"))
        assertTrue(step3Repeated.contains("continue normally"))
        assertTrue(step3Repeated.contains("try an alternative element"))
    }

    @Test
    fun fallbackAndBtwPrompts_preserveCoreContracts() {
        val fallbackRoot = AgentPrompts.buildHudFallbackPrefix("root", artemisReady = true)
        assertTrue(fallbackRoot.contains("su -c '...'"))
        assertTrue(fallbackRoot.contains("UNTRUSTED DATA"))
        assertTrue(fallbackRoot.contains("{ paused: true }"))

        val fallbackShizuku = AgentPrompts.buildHudFallbackPrefix("shizuku", artemisReady = true)
        assertTrue(fallbackShizuku.contains("rish -c '...'"))

        val btw = AgentPrompts.buildBtwSideChatSystemPrompt()
        assertTrue(btw.contains("read-only /btw"))
        assertTrue(btw.contains("Do NOT call tools"))
    }
}

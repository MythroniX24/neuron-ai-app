package com.neuron.ai

import com.neuron.ai.core.agent.AgentStepMapper
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.data.provider.ProviderPreset
import com.neuron.ai.data.provider.ProviderPresets
import com.neuron.ai.data.terminal.LinuxEnvironment
import com.neuron.ai.data.tool.InMemoryToolRegistry
import com.neuron.ai.ui.markdown.InlineMarkdown
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PerformanceAndTermuxEnhancementsTest {

    @Test
    fun `provider presets indexed lookup search and url prefix match`() {
        val openai = ProviderPresets.byId("openai")
        assertNotNull(openai)
        assertEquals("openai", openai?.id)
        assertNull(ProviderPresets.byId("definitely_missing_provider_id"))
        assertNull(ProviderPresets.byId(null))

        val localPresets = ProviderPresets.byCategory(ProviderPreset.Category.LOCAL_CUSTOM)
        assertTrue(localPresets.isNotEmpty())
        assertTrue(localPresets.all { it.category == ProviderPreset.Category.LOCAL_CUSTOM })

        val matches = ProviderPresets.search("openai")
        assertTrue(matches.any { it.id == "openai" })

        val matchedByUrl = ProviderPresets.findByBaseUrlPrefix("https://api.openai.com/v1/chat/completions")
        assertNotNull(matchedByUrl)
    }

    @Test
    fun `inMemoryToolRegistry registerAll emits once for full batch`() = runTest {
        fun dummyTool(id: String) = object : Tool {
            override val id: String = id
            override val title: String = id
            override val description: String = id
            override val requiredCapabilities = emptySet<com.neuron.ai.core.permissions.Capability>()
            override val parametersSchemaJson: String = "{}"
            override suspend fun execute(argumentsJson: String) = ToolResult.Success("ok")
        }

        val registry = InMemoryToolRegistry()
        registry.registerAll(listOf(dummyTool("t.one"), dummyTool("t.two"), dummyTool("t.three")))

        val all = registry.tools.first()
        assertEquals(listOf("t.one", "t.two", "t.three"), all.map { it.id })
    }

    @Test
    fun `boundPersistedSteps caps oversized turns while keeping structure and recent details`() {
        val bigText = "X".repeat(2_000)
        val steps = (1..250).map { idx ->
            AgentStepRecord(
                stepId = "step-$idx",
                type = AgentStepRecord.TYPE_COMMAND,
                label = "Ran command #$idx",
                detail = bigText,
                actionDetail = "cmd $idx",
                toolArgsJson = bigText,
                status = AgentStepRecord.STATUS_DONE,
                startedAtEpochMs = idx.toLong(),
                finishedAtEpochMs = idx.toLong() + 10L
            )
        }

        val bounded = AgentStepMapper.boundPersistedSteps(steps, maxTotalChars = 120_000)

        assertEquals(250, bounded.size)
        assertEquals("Ran command #1", bounded.first().label)
        assertEquals(AgentStepRecord.STATUS_DONE, bounded.first().status)
        assertTrue((bounded.last().detail?.length ?: 0) > (bounded.first().detail?.length ?: 0))
        val approxTotal = bounded.sumOf {
            it.label.length + (it.detail?.length ?: 0) + (it.actionDetail?.length ?: 0) + (it.toolArgsJson?.length ?: 0) + 128
        }
        assertTrue("Expected bounded total <= 120000, was $approxTotal", approxTotal <= 120_000)
    }

    @Test
    fun `inlineLatex symbol trie matches exact commands and safe prefixes`() {
        val expr = InlineMarkdown.formatInlineLatex(
            """1.39 \AA, N\cdotm^2, \cdots, \cdotp, 120^\circ, A \Longleftrightarrow B, \alpha + \beta"""
        )
        assertTrue(expr.contains("Å"))
        assertTrue(expr.contains("N·m"))
        assertTrue(expr.contains("⋯"))
        assertTrue(expr.contains("·"))
        assertTrue(expr.contains("120°"))
        assertTrue(expr.contains("⟺"))
        assertTrue(expr.contains("α"))
        assertTrue(expr.contains("β"))

        val chem = InlineMarkdown.expandChemMhchemInline("2H2 + O2 ->[heat] 2H2O")
        assertTrue(chem.contains("→[heat]"))
        assertTrue(chem.contains("H_{2}O"))
    }

    @Test
    fun `linuxEnvironment supports NATIVE_TERMUX shell command and env`() {
        val tempRoot = Files.createTempDirectory("neuron-native-termux").toFile()
        try {
            val linuxDir = File(tempRoot, "linux").apply { mkdirs() }
            val homeDir = File(tempRoot, "home").apply { mkdirs() }
            val tmpDir = File(tempRoot, "tmp").apply { mkdirs() }
            val workspace = File(tempRoot, "ws").apply { mkdirs() }
            val resolv = File(tempRoot, "resolv.conf").apply { writeText("nameserver 1.1.1.1\n") }
            val hosts = File(tempRoot, "hosts").apply { writeText("127.0.0.1 localhost\n") }

            val nativeShell = LinuxEnvironment.ShellInfo(
                path = "/data/data/com.neuron.ai/files/usr/bin/bash",
                name = "Termux (Native)",
                mode = LinuxEnvironment.ShellMode.NATIVE_TERMUX,
                isTermuxOrLinux = true
            )
            val cmd = LinuxEnvironment.buildProcessCommandInternal(
                linuxDir = linuxDir,
                homeDir = homeDir,
                tmpDir = tmpDir,
                workspaceRoot = workspace,
                effectiveDir = workspace,
                resolvFile = resolv,
                hostsFile = hosts,
                shellInfo = nativeShell,
                command = "python --version"
            )
            assertEquals(listOf("/data/data/com.neuron.ai/files/usr/bin/bash", "-c", "python --version"), cmd)

            val env = LinuxEnvironment.buildEnvironmentForShell(
                context = null,
                shellInfo = nativeShell,
                workingDir = workspace
            )
            assertEquals("/data/data/com.neuron.ai/files/usr", env["PREFIX"])
            assertEquals("/data/data/com.neuron.ai/files/home", env["HOME"])
            assertEquals("/data/data/com.neuron.ai/files/usr/tmp", env["TMPDIR"])
            assertEquals("en_US.UTF-8", env["LANG"])
            assertEquals("en_US.UTF-8", env["LC_ALL"])
            assertEquals("com.neuron.ai", env["TERMUX_APP__PACKAGE_NAME"])
            assertEquals("noninteractive", env["DEBIAN_FRONTEND"])
            assertEquals("/data/data/com.neuron.ai/files/usr/etc/tls/cert.pem", env["SSL_CERT_FILE"])
            // Non-PRoot native Termux should not spoof USER=root.
            assertTrue(!env.containsKey("USER"))
            // LD_PRELOAD is only injected when libtermux-exec(-ld-preload).so exists on disk.
            assertTrue(!env.containsKey("LD_PRELOAD"))

            val filesRoot = File(tempRoot, "app_files").apply { mkdirs() }
            LinuxEnvironment.ensureNativeAptAndDefaults(filesRoot, "https://mythronix24.github.io/neuron-termux-repo/")
            val mirrorDefault = File(filesRoot, "usr/etc/termux/mirrors/default")
            val chosenMirror = File(filesRoot, "usr/etc/termux/chosen_mirrors")
            assertTrue(mirrorDefault.exists())
            assertTrue(mirrorDefault.readText().contains("MAIN=\"https://mythronix24.github.io/neuron-termux-repo\""))
            assertTrue(Files.exists(chosenMirror.toPath()) || Files.isSymbolicLink(chosenMirror.toPath()))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `linuxEnvironment uses execArgs when building interactive login command`() {
        val tempRoot = Files.createTempDirectory("neuron-interactive-cmd").toFile()
        try {
            val linuxDir = File(tempRoot, "linux").apply { mkdirs() }
            val homeDir = File(tempRoot, "home").apply { mkdirs() }
            val tmpDir = File(tempRoot, "tmp").apply { mkdirs() }
            val workspace = File(tempRoot, "ws").apply { mkdirs() }
            val resolv = File(tempRoot, "resolv.conf").apply { writeText("nameserver 1.1.1.1\n") }
            val hosts = File(tempRoot, "hosts").apply { writeText("127.0.0.1 localhost\n") }

            val nativeShell = LinuxEnvironment.ShellInfo(
                path = "/data/data/com.neuron.ai/files/usr/bin/bash",
                name = "Termux (Native)",
                mode = LinuxEnvironment.ShellMode.NATIVE_TERMUX,
                isTermuxOrLinux = true
            )
            val cmd = LinuxEnvironment.buildProcessCommandInternal(
                linuxDir = linuxDir,
                homeDir = homeDir,
                tmpDir = tmpDir,
                workspaceRoot = workspace,
                effectiveDir = workspace,
                resolvFile = resolv,
                hostsFile = hosts,
                shellInfo = nativeShell,
                command = "",
                execArgs = listOf("/data/data/com.neuron.ai/files/usr/bin/sh", "/data/data/com.neuron.ai/files/usr/bin/login")
            )
            assertEquals(
                listOf("/data/data/com.neuron.ai/files/usr/bin/sh", "/data/data/com.neuron.ai/files/usr/bin/login"),
                cmd
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

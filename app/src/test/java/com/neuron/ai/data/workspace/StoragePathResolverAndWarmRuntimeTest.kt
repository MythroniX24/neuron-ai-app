package com.neuron.ai.data.workspace

import com.neuron.ai.data.terminal.WarmRuntimeExecutor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StoragePathResolverAndWarmRuntimeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `external storage paths are never nested inside app workspace root`() {
        val extRoot = tmp.newFolder("ext0")
        val wsRoot = tmp.newFolder("app_ws")

        val downloadTarget = File(extRoot, "Download/guide.md")
        val byAbsolute = StoragePathResolver.resolve(
            rawPath = downloadTarget.absolutePath,
            allowOutside = true,
            workspaceRoot = wsRoot,
            externalRoot = extRoot,
            appFilesDir = wsRoot.parentFile
        )
        assertTrue(byAbsolute is StoragePathResolver.Result.Resolved)
        val resolvedAbs = (byAbsolute as StoragePathResolver.Result.Resolved).file
        assertEquals(downloadTarget.canonicalPath, resolvedAbs.canonicalPath)
        assertTrue(!resolvedAbs.canonicalPath.startsWith(wsRoot.canonicalPath))

        val byShortcut = StoragePathResolver.resolve(
            rawPath = "Download/guide.md",
            allowOutside = true,
            workspaceRoot = wsRoot,
            externalRoot = extRoot,
            appFilesDir = wsRoot.parentFile
        )
        assertTrue(byShortcut is StoragePathResolver.Result.Resolved)
        assertEquals(
            downloadTarget.canonicalPath,
            (byShortcut as StoragePathResolver.Result.Resolved).file.canonicalPath
        )

        val blocked = StoragePathResolver.resolve(
            rawPath = "/storage/emulated/0/Download/guide.md",
            allowOutside = false,
            workspaceRoot = wsRoot,
            externalRoot = extRoot,
            appFilesDir = wsRoot.parentFile
        )
        assertTrue(blocked is StoragePathResolver.Result.Blocked)
    }

    @Test
    fun `path traversal is always blocked`() {
        val wsRoot = tmp.newFolder("app_ws2")
        val blocked = StoragePathResolver.resolve(
            rawPath = "../../etc/passwd",
            allowOutside = true,
            workspaceRoot = wsRoot,
            externalRoot = tmp.newFolder("ext2"),
            appFilesDir = wsRoot.parentFile
        )
        assertTrue(blocked is StoragePathResolver.Result.Blocked)
    }

    @Test
    fun `warm runtime normalizes workspace paths and strips ANSI codes`() {
        val ws = tmp.newFolder("ws")
        val cmd = WarmRuntimeExecutor.normalizeWorkspacePaths(
            "cat /workspace/src/Main.kt && ls /workspace",
            ws
        )
        assertTrue(cmd.contains(ws.absolutePath))
        assertTrue(!cmd.contains("/workspace"))

        val cleaned = WarmRuntimeExecutor.stripAnsiAndNoise(
            "\u001B[32mhello\u001B[0m\nworld\r\n"
        )
        assertEquals("hello\nworld", cleaned)
    }
}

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
        val byAbsolute = StoragePathResolver.resolvePath(
            rawPath = downloadTarget.absolutePath,
            workspaceRoot = wsRoot,
            allowOutside = true,
            externalStorageRoot = extRoot
        )
        assertTrue(byAbsolute is StoragePathResolver.Result.Allowed)
        val resolvedAbs = (byAbsolute as StoragePathResolver.Result.Allowed).file
        assertEquals(downloadTarget.canonicalPath, resolvedAbs.canonicalPath)
        assertTrue(resolvedAbs.canonicalPath.startsWith(wsRoot.canonicalPath).not())

        val byShortcut = StoragePathResolver.resolvePath(
            rawPath = "Download/guide.md",
            workspaceRoot = wsRoot,
            allowOutside = true,
            externalStorageRoot = extRoot
        )
        assertTrue(byShortcut is StoragePathResolver.Result.Allowed)
        assertEquals(
            downloadTarget.canonicalPath,
            (byShortcut as StoragePathResolver.Result.Allowed).file.canonicalPath
        )

        val blocked = StoragePathResolver.resolvePath(
            rawPath = "/storage/emulated/0/Download/guide.md",
            workspaceRoot = wsRoot,
            allowOutside = false,
            externalStorageRoot = extRoot
        )
        assertTrue(blocked is StoragePathResolver.Result.Blocked)
    }

    @Test
    fun `path traversal is always blocked`() {
        val wsRoot = tmp.newFolder("app_ws2")
        val blocked = StoragePathResolver.resolvePath(
            rawPath = "../../etc/passwd",
            workspaceRoot = wsRoot,
            allowOutside = true,
            externalStorageRoot = tmp.newFolder("ext2")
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
        assertTrue(cmd.contains("/workspace").not())

        val cleaned = WarmRuntimeExecutor.stripAnsiAndNoise(
            "\u001B[32mhello\u001B[0m\nworld\r\n"
        )
        assertEquals("hello\nworld", cleaned)
    }
}

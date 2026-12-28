package com.lagradost.cloudstream3.desktop.pluginworker

import com.lagradost.common.logging.AppLogger
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinNT
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.HexFormat

/** Runs inside the restricted worker only. Leftovers are retained on any uncertainty. */
internal object ScopedWorkerStageCleanup {
    fun identity(path: Path): String {
        val kernel = Kernel32.INSTANCE
        val handle = kernel.CreateFile(
            path.toString(),
            0x80,
            WinNT.FILE_SHARE_READ or WinNT.FILE_SHARE_WRITE or WinNT.FILE_SHARE_DELETE,
            null,
            WinNT.OPEN_EXISTING,
            WinNT.FILE_FLAG_BACKUP_SEMANTICS or WinNT.FILE_FLAG_OPEN_REPARSE_POINT,
            null,
        )
        check(handle != null && handle.pointer != null && Pointer.nativeValue(handle.pointer) != -1L)
        try {
            Memory(8).use { flags ->
                check(kernel.GetFileInformationByHandleEx(handle, 9, flags, WinDef.DWORD(8)))
                check(flags.getInt(0) and WinNT.FILE_ATTRIBUTE_REPARSE_POINT == 0)
            }
            Memory(24).use { id ->
                check(kernel.GetFileInformationByHandleEx(handle, 18, id, WinDef.DWORD(24)))
                return HexFormat.of().formatHex(id.getByteArray(0, 24))
            }
        } finally {
            kernel.CloseHandle(handle)
        }
    }
    fun create(root: Path): Path {
        var entries = 0
        var stages = 0
        Files.newDirectoryStream(root).use { stream ->
            for (entry in stream) {
                require(++entries <= 1024) { "Worker storage entry limit exceeded" }
                if (entry.fileName.toString().startsWith("plugin-")) stages++
            }
        }
        require(stages < 32) { "Worker stage limit exceeded" }
        return Files.createTempDirectory(root, "plugin-")
    }

    fun clean(stage: Path, key: Any) {
        runCatching {
            require(stage.isAbsolute && stage.fileName.toString().startsWith("plugin-"))
            val actual = Files.readAttributes(stage, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            require(actual.isDirectory && identity(stage) == key && !isReparse(stage))
            var count = 0
            fun admit() {
                require(++count <= 20_000)
            }
            Files.walkFileTree(
                stage,
                emptySet(),
                16,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        admit()
                        return if (isReparse(dir)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
                    }
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        admit()
                        if (!isReparse(file)) Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }
                    override fun postVisitDirectory(dir: Path, failure: java.io.IOException?): FileVisitResult {
                        if (failure != null) throw failure
                        if (!isReparse(dir)) Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }.onFailure { AppLogger.w("Plugin worker stage cleanup incomplete") }
    }

    private fun isReparse(path: Path): Boolean {
        val flags = Kernel32.INSTANCE.GetFileAttributes(path.toString())
        check(flags != -1) { "Cannot inspect worker stage" }
        return flags and 0x400 != 0
    }
}

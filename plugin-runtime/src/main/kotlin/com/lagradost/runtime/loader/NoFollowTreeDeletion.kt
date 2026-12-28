package com.lagradost.runtime.loader

import com.sun.jna.Memory
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinNT
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes

/** Deletes an owned tree without enumerating symbolic links or Windows reparse points. */
object NoFollowTreeDeletion {
    fun isDirectoryWithoutLinks(path: Path): Boolean {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        // Windows junctions can appear as ordinary directories in BasicFileAttributes.
        val reparse = if (Platform.isWindows()) {
            val flags = Kernel32.INSTANCE.GetFileAttributes(path.toAbsolutePath().toString())
            if (flags == -1) throw IOException("Cannot inspect cleanup path: $path")
            flags and WinNT.FILE_ATTRIBUTE_REPARSE_POINT != 0
        } else {
            false
        }
        return attrs.isDirectory && !attrs.isSymbolicLink && !attrs.isOther && !reparse
    }

    fun delete(path: Path) {
        traverse(path)
    }

    /** Delete a single regular file without traversing links or directories. */
    fun deleteRegularFile(path: Path) {
        traverse(path, fileOnly = true)
    }

    private fun traverse(path: Path, fileOnly: Boolean = false): Boolean {
        val absolute = path.toAbsolutePath().normalize()
        val root = absolute.root ?: throw IOException("Cleanup path has no root")
        if (absolute == root) throw IOException("Refusing to delete a filesystem root")
        if (Platform.isWindows()) {
            deleteWindows(absolute, root, fileOnly)
        } else {
            Files.newDirectoryStream(root).use { stream ->
                @Suppress("UNCHECKED_CAST")
                val secure = stream as? SecureDirectoryStream<Path>
                    ?: throw IOException("Secure directory traversal is unavailable")
                try {
                    deleteSecurePath(secure, absolute, 0, fileOnly)
                } catch (missing: NoSuchFileException) {
                    if (!Files.notExists(absolute, NOFOLLOW_LINKS)) throw missing
                }
            }
        }
        return true
    }

    private fun deleteSecurePath(parent: SecureDirectoryStream<Path>, path: Path, index: Int, fileOnly: Boolean) {
        val name = path.getName(index)
        if (index < path.nameCount - 1) {
            parent.newDirectoryStream(name, NOFOLLOW_LINKS).use { deleteSecurePath(it, path, index + 1, fileOnly) }
        } else {
            if (fileOnly) {
                val attrs = parent.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
                if (!attrs.isRegularFile || attrs.isSymbolicLink || attrs.isOther) throw IOException("Not a regular cleanup file: $path")
                parent.deleteFile(name)
            } else {
                deleteSecureEntry(parent, name, 0)
            }
        }
    }

    private fun deleteSecureEntry(parent: SecureDirectoryStream<Path>, name: Path, depth: Int) {
        if (depth > 256) throw IOException("Cleanup directory is too deep")
        val attrs = parent.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
            .readAttributes()
        if (attrs.isDirectory && !attrs.isSymbolicLink && !attrs.isOther) {
            parent.newDirectoryStream(name, NOFOLLOW_LINKS).use { child ->
                for (entry in child) deleteSecureEntry(child, entry.fileName, depth + 1)
            }
            parent.deleteDirectory(name)
        } else {
            parent.deleteFile(name)
        }
    }

    // Lock every ancestor against write/delete sharing before opening the next component.
    // Inspect, enumerate and delete through the opened handle, including reparse points.
    private fun deleteWindows(path: Path, root: Path, fileOnly: Boolean) {
        val handles = ArrayDeque<WinNT.HANDLE>()
        try {
            var current = root
            val rootHandle = openWindows(current, delete = false) ?: throw IOException("Cannot open volume root")
            handles.addLast(rootHandle)
            if (windowsAttributes(rootHandle) and REPARSE != 0) throw IOException("Reparse point in cleanup path")
            for (index in 0 until path.nameCount - 1) {
                current = current.resolve(path.getName(index))
                val handle = openWindows(current, delete = false) ?: return
                handles.addLast(handle)
                val attrs = windowsAttributes(handle)
                if (attrs and REPARSE != 0 || attrs and DIRECTORY == 0) {
                    throw IOException("Unsafe cleanup ancestor: $current")
                }
            }
            deleteWindowsEntry(path, 0, fileOnly)
        } finally {
            while (handles.isNotEmpty()) Kernel32.INSTANCE.CloseHandle(handles.removeLast())
        }
    }

    private const val REPARSE = 0x400
    private const val DIRECTORY = 0x10

    private fun openWindows(path: Path, delete: Boolean): WinNT.HANDLE? {
        val absolute = path.toString()
        val nativePath = if (absolute.startsWith("\\\\?\\")) {
            absolute
        } else if (absolute.startsWith("\\\\")) {
            "\\\\?\\UNC\\" + absolute.substring(2)
        } else {
            "\\\\?\\" + absolute
        }
        val handle = Kernel32.INSTANCE.CreateFile(
            nativePath,
            0x80 or 0x1 or (if (delete) 0x10000 else 0), // READ_ATTRIBUTES, LIST_DIRECTORY, DELETE
            0x1, // FILE_SHARE_READ only
            null,
            3,
            0x02000000 or 0x00200000,
            null, // OPEN_EXISTING, BACKUP_SEMANTICS, OPEN_REPARSE_POINT
        )
        if (handle == WinBase.INVALID_HANDLE_VALUE) {
            val error = Kernel32.INSTANCE.GetLastError()
            if (error == 2 || error == 3) return null
            throw IOException("Cannot lock cleanup entry $path (Windows error $error)")
        }
        return handle
    }

    private fun windowsAttributes(handle: WinNT.HANDLE): Int = Memory(8).use { info ->
        if (!Kernel32.INSTANCE.GetFileInformationByHandleEx(handle, 9, info, WinDef.DWORD(8))) {
            throw IOException("Cannot inspect cleanup handle (Windows error ${Kernel32.INSTANCE.GetLastError()})")
        }
        info.getInt(0) // FILE_ATTRIBUTE_TAG_INFO
    }

    private fun deleteWindowsEntry(path: Path, depth: Int, fileOnly: Boolean = false) {
        if (depth > 256) throw IOException("Cleanup directory is too deep")
        val handle = openWindows(path, delete = true) ?: return
        try {
            val attrs = windowsAttributes(handle)
            if (fileOnly && (attrs and (DIRECTORY or REPARSE) != 0)) throw IOException("Not a regular cleanup file: $path")
            if (attrs and DIRECTORY != 0 && attrs and REPARSE == 0) {
                // FILE_ID_BOTH_DIR_INFO, read from the locked directory handle.
                Memory(65536).use { buffer ->
                    while (true) {
                        if (!Kernel32.INSTANCE.GetFileInformationByHandleEx(handle, 10, buffer, WinDef.DWORD(65536))) {
                            val error = Kernel32.INSTANCE.GetLastError()
                            if (error == 18) break // ERROR_NO_MORE_FILES
                            throw IOException("Cannot enumerate cleanup directory (Windows error $error)")
                        }
                        var offset = 0L
                        while (true) {
                            if (offset + 104 > 65536) throw IOException("Invalid directory information")
                            val next = buffer.getInt(offset).toLong() and 0xffffffffL
                            val length = buffer.getInt(offset + 60).toLong() and 0xffffffffL
                            if (length % 2 != 0L || offset + 104 + length > 65536) {
                                throw IOException("Invalid directory entry")
                            }
                            val name = String(buffer.getByteArray(offset + 104, length.toInt()), Charsets.UTF_16LE)
                            if (name != "." && name != "..") {
                                if (name.isEmpty() || name.any { it == '\\' || it == '/' || it == ':' || it == '\u0000' }) {
                                    throw IOException("Invalid cleanup entry name")
                                }
                                deleteWindowsEntry(path.resolve(name), depth + 1)
                            }
                            if (next == 0L) break
                            if (next < 104 + length || offset + next >= 65536) {
                                throw IOException("Invalid directory entry offset")
                            }
                            offset += next
                        }
                    }
                }
            }
            Memory(1).use { disposition ->
                disposition.setByte(0, 1) // FILE_DISPOSITION_INFO.DeleteFile (BOOLEAN)
                if (!Kernel32.INSTANCE.SetFileInformationByHandle(handle, 4, disposition, WinDef.DWORD(1))) {
                    throw IOException("Cannot delete cleanup handle $path (Windows error ${Kernel32.INSTANCE.GetLastError()})")
                }
            }
        } finally {
            Kernel32.INSTANCE.CloseHandle(handle)
        }
    }

    /** Best-effort cleanup for temporary directories whose previous cleanup ignored failures. */
    fun deleteIfPossible(path: Path): Boolean = try {
        traverse(path)
    } catch (_: IOException) {
        false
    } catch (_: DirectoryIteratorException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

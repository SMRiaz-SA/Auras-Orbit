package com.lagradost.cloudstream3.desktop.pluginworker

import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinNT
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView

/** Pins an administrator-installed launcher and its ancestors until this process exits. */
internal object WindowsTrustedLauncher {
    private val pinned = mutableMapOf<String, List<WinNT.HANDLE>>()
    private val trustedSids = setOf(
        "S-1-5-18",
        "S-1-5-32-544",
        "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464",
    )
    private val writes = setOf(
        AclEntryPermission.WRITE_DATA,
        AclEntryPermission.APPEND_DATA,
        AclEntryPermission.WRITE_ATTRIBUTES,
        AclEntryPermission.WRITE_NAMED_ATTRS,
        AclEntryPermission.DELETE,
        AclEntryPermission.DELETE_CHILD,
        AclEntryPermission.WRITE_ACL,
        AclEntryPermission.WRITE_OWNER,
    )

    @Synchronized
    fun pin(launcher: File) {
        val path = launcher.toPath().toAbsolutePath()
        require(path == path.normalize() && path.root != null) { "Invalid trusted launcher path" }
        if (pinned.containsKey(path.toString())) return
        pinned[path.toString()] = openPinned(path)
    }

    fun <T> withPinned(file: File, operation: () -> T): T {
        val handles = openPinned(file.toPath().toAbsolutePath())
        return try {
            operation()
        } finally {
            handles.asReversed().forEach { Kernel32.INSTANCE.CloseHandle(it) }
        }
    }

    private fun openPinned(path: java.nio.file.Path): List<WinNT.HANDLE> {
        require(path == path.normalize() && path.root != null) { "Invalid trusted launcher path" }
        val components = generateSequence(path) { it.parent }.toList().asReversed()
        val handles = mutableListOf<WinNT.HANDLE>()
        try {
            for ((index, component) in components.withIndex()) {
                val handle = Kernel32.INSTANCE.CreateFile(
                    component.toString(),
                    WinNT.GENERIC_READ or WinNT.READ_CONTROL,
                    WinNT.FILE_SHARE_READ or (if (index < components.lastIndex) WinNT.FILE_SHARE_WRITE else 0),
                    null,
                    WinNT.OPEN_EXISTING,
                    WinNT.FILE_FLAG_BACKUP_SEMANTICS or WinNT.FILE_FLAG_OPEN_REPARSE_POINT,
                    null,
                )
                check(
                    handle != null && handle.pointer != null &&
                        Pointer.nativeValue(handle.pointer) != -1L,
                ) { "Cannot pin trusted launcher component" }
                handles.add(handle)
                // FileAttributeTagInfo is read from the pinned handle, without following reparse points.
                Memory(8).use { info ->
                    check(Kernel32.INSTANCE.GetFileInformationByHandleEx(handle, 9, info, WinDef.DWORD(8))) {
                        "Cannot inspect trusted launcher component"
                    }
                    check(info.getInt(0) and WinNT.FILE_ATTRIBUTE_REPARSE_POINT == 0) {
                        "Redirected trusted launcher component"
                    }
                }
                val acl = Files.getFileAttributeView(component, AclFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
                    ?: error("Windows launcher ACL unavailable")
                fun trusted(name: String) = Advapi32Util.getAccountByName(name).sidString in trustedSids
                check(trusted(acl.owner.name)) { "Launcher requires an administrator-installed owner" }
                for (entry in acl.acl) {
                    if (entry.type() != AclEntryType.ALLOW) continue
                    // A volume root may allow creating new directories without permitting
                    // replacement of the existing pinned installation.
                    val dangerous = entry.permissions().intersect(writes).toMutableSet()
                    if (index == 0) dangerous.remove(AclEntryPermission.APPEND_DATA)
                    check(dangerous.isEmpty() || trusted(entry.principal().name)) {
                        "Launcher installation has a writable component"
                    }
                }
            }
            return handles
        } catch (failure: Throwable) {
            handles.asReversed().forEach { Kernel32.INSTANCE.CloseHandle(it) }
            throw failure
        }
    }
}

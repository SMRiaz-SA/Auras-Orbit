package com.lagradost.cloudstream3.desktop.pluginbrowser;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.Advapi32;
import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.UUID;

/** Short, private transient directory for launching Windows browser processes. */
public final class BrowserWorkerDirectory {
    private BrowserWorkerDirectory() {}

    private interface SecurityDescriptorApi extends StdCallLibrary {
        SecurityDescriptorApi INSTANCE = Native.load("Advapi32", SecurityDescriptorApi.class);
        boolean ConvertStringSecurityDescriptorToSecurityDescriptorW(
            WString text, int revision, PointerByReference descriptor, Pointer size);
    }

    public static Path create() throws IOException {
        Path base = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        if (base.toString().length() > 170) throw new IOException("Browser temporary path is too long");
        if (!System.getProperty("os.name").startsWith("Windows"))
            return Files.createTempDirectory(base, "ob-");

        var token = new WinNT.HANDLEByReference();
        if (!Advapi32.INSTANCE.OpenProcessToken(Kernel32.INSTANCE.GetCurrentProcess(), 0x0008, token))
            throw new IOException("Cannot inspect Windows process identity: " + Native.getLastError());
        String sid;
        String accountName;
        try {
            var account = Advapi32Util.getTokenAccount(token.getValue());
            sid = account.sidString;
            accountName = account.fqn;
        } finally {
            Kernel32.INSTANCE.CloseHandle(token.getValue());
        }
        var owner = base.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(accountName);
        Path dir = base.resolve("ob-" + UUID.randomUUID().toString().replace("-", ""));
        // NIO creation ACLs cannot protect the DACL from parent inheritance.
        // Supply a protected DACL directly to CreateDirectory instead.
        var descriptor = new PointerByReference();
        String sddl = "O:" + sid + "D:P(A;OICI;FA;;;" + sid + ")";
        if (!SecurityDescriptorApi.INSTANCE.ConvertStringSecurityDescriptorToSecurityDescriptorW(
                new WString(sddl), 1, descriptor, null))
            throw new IOException("Cannot create Windows security descriptor: " + Native.getLastError());
        try {
            var attributes = new WinBase.SECURITY_ATTRIBUTES();
            attributes.lpSecurityDescriptor = descriptor.getValue();
            if (!Kernel32.INSTANCE.CreateDirectory(dir.toString(), attributes))
                throw new IOException("Cannot create private browser directory: " + Native.getLastError());
        } finally {
            Kernel32.INSTANCE.LocalFree(descriptor.getValue());
        }
        try {
            var acl = Files.getFileAttributeView(dir, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (acl == null || !owner.equals(acl.getOwner()) || acl.getAcl().isEmpty()
                || acl.getAcl().stream().anyMatch(e -> e.type() != AclEntryType.ALLOW || !owner.equals(e.principal())))
                throw new IOException("Browser temporary directory ACL is not private");
            return dir;
        } catch (IOException | RuntimeException failure) {
            try { Files.deleteIfExists(dir); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }
}

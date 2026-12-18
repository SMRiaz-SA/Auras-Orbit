package com.lagradost.cloudstream3.desktop.pluginbrowser;

import java.nio.file.Files;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.util.EnumSet;

/** Standalone proof of transient directory isolation and cleanup. */
public final class BrowserWorkerDirectoryProof {
    public static void main(String[] args) throws Exception {
        var first = BrowserWorkerDirectory.create();
        java.nio.file.Path second = null;
        try {
            second = BrowserWorkerDirectory.create();
            if (first.equals(second) || !Files.isDirectory(first) || !Files.isDirectory(second))
                throw new AssertionError("Transient directories must be distinct");
            if (System.getProperty("os.name").startsWith("Windows")) {
                var acl = Files.getFileAttributeView(first, AclFileAttributeView.class);
                var owner = acl.getOwner();
                if (acl.getAcl().size() != 1 || acl.getAcl().stream().anyMatch(entry ->
                        entry.type() != AclEntryType.ALLOW || !entry.principal().equals(owner)
                        || !entry.permissions().containsAll(EnumSet.allOf(AclEntryPermission.class))))
                    throw new AssertionError("Unexpected transient directory principal");
                var child = Files.createDirectory(first.resolve("child"));
                try {
                    var childAcl = Files.getFileAttributeView(child, AclFileAttributeView.class);
                    if (childAcl.getAcl().isEmpty() || childAcl.getAcl().stream().anyMatch(e -> !e.principal().equals(owner)))
                        throw new AssertionError("Unexpected inherited principal");
                } finally {
                    Files.deleteIfExists(child);
                }
            }
        } finally {
            Files.deleteIfExists(first);
            if (second != null) Files.deleteIfExists(second);
        }
        if (Files.exists(first) || Files.exists(second)) throw new AssertionError("Cleanup failed");
        System.out.println("BROWSER_WORKER_DIRECTORY_PROOF_PASSED");
    }
}

package com.auras.orbit.extensions;

import java.io.File;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeNoException;

public final class ManagedPluginArchiveTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void exactManagedArchiveRequired() throws Exception {
        File root = temporary.newFolder("files");
        File directory = new File(root, "cloudstream/plugins");
        assertTrue(directory.mkdirs());
        File expected = new File(directory, "plugin-fixture.cs3");
        Files.write(expected.toPath(), new byte[]{1});
        File other = new File(directory, "plugin-other.cs3");
        Files.write(other.toPath(), new byte[]{1});
        File outside = temporary.newFile("outside.cs3");
        assertTrue(CloudStreamExtensionManager.isManagedArchive(root, directory, expected, expected));
        assertFalse(CloudStreamExtensionManager.isManagedArchive(root, directory, expected, other));
        assertFalse(CloudStreamExtensionManager.isManagedArchive(root, directory, expected, outside));
        assertFalse(CloudStreamExtensionManager.isManagedArchive(root, directory, expected,
                new File(directory, "../plugins/plugin-fixture.cs3")));
    }

    @Test public void symbolicArchiveCannotBeAdmitted() throws Exception {
        File root = temporary.newFolder("files");
        File directory = new File(root, "cloudstream/plugins");
        assertTrue(directory.mkdirs());
        File outside = temporary.newFile("outside.cs3");
        File expected = new File(directory, "plugin-fixture.cs3");
        try { Files.createSymbolicLink(expected.toPath(), outside.toPath()); }
        catch (java.io.IOException | UnsupportedOperationException | SecurityException unavailable) {
            assumeNoException(unavailable);
        }
        assertFalse(CloudStreamExtensionManager.isManagedArchive(root, directory, expected, expected));
    }
}

package com.auras.orbit.extensions;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class IsolatedPluginPolicyTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String A = String.join("", Collections.nCopies(64, "a"));
    private static final String B = String.join("", Collections.nCopies(64, "b"));

    @Test public void updateRequiresNewConsentWithoutDowngrade() throws Exception {
        File file = new File(folder.getRoot(), "actual.json");
        IsolatedPluginPolicy policy = new IsolatedPluginPolicy(file);
        assertTrue(policy.configure("plugin", "profile", A, true, Collections.singleton("https://example.org")));
        assertTrue(policy.required("plugin", "profile"));
        assertTrue(policy.approved("plugin", "profile", A));
        assertFalse(policy.approved("plugin", "profile", B));
        assertTrue(policy.grantedOrigins("plugin", "profile", B).isEmpty());
        assertFalse(policy.required("plugin", "other-profile"));
        assertTrue(policy.configure("plugin", "profile", A, false, Collections.emptySet()));
        assertFalse(policy.required("plugin", "profile", A));
        assertTrue(policy.required("plugin", "profile", B));
        assertFalse(policy.approved("plugin", "profile", B));
    }

    @Test public void failedReplacementPreservesPreviousConsent() throws Exception {
        File file = new File(folder.getRoot(), "policy.json");
        IsolatedPluginPolicy original = new IsolatedPluginPolicy(file);
        assertTrue(original.configure("plugin", "profile", A, true, Collections.singleton("https://example.org")));
        byte[] before = Files.readAllBytes(file.toPath());
        IsolatedPluginPolicy failing = new IsolatedPluginPolicy(file, (tmp, dest) -> { throw new IOException("fixture"); });
        assertFalse(failing.configure("plugin", "profile", B, false, Collections.emptySet()));
        assertArrayEquals(before, Files.readAllBytes(file.toPath()));
        assertTrue(failing.required("plugin", "profile"));
        assertTrue(failing.approved("plugin", "profile", A));
        assertFalse(failing.approved("plugin", "profile", B));
    }

    @Test public void corruptPolicyFailsClosed() throws Exception {
        File file = folder.newFile("corrupt.json");
        Files.write(file.toPath(), "{broken".getBytes(StandardCharsets.UTF_8));
        IsolatedPluginPolicy policy = new IsolatedPluginPolicy(file);
        assertTrue(policy.required("plugin", "profile"));
        assertFalse(policy.approved("plugin", "profile", A));
        assertFalse(policy.configure("plugin", "profile", A, false, Collections.emptySet()));
    }
}

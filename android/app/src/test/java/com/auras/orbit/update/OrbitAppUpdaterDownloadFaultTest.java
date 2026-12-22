package com.auras.orbit.update;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestException;
import java.security.MessageDigest;
import org.junit.Test;

public final class OrbitAppUpdaterDownloadFaultTest {
    private static final byte[] DATA = new byte[] {1, 2, 3, 4};

    private static OrbitAppUpdater.Digest digest(byte[] data) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder encoded = new StringBuilder("sha256:");
        for (byte value : hash) encoded.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return OrbitAppUpdater.Digest.parse(encoded.toString());
    }

    @Test public void completeDownloadCopiesAndReportsProgress() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long[] progress = {0};
        OrbitAppUpdater.copyVerifiedApk(new ByteArrayInputStream(DATA), out, DATA.length,
                digest(DATA), (done, total) -> { assertEquals(DATA.length, total); progress[0] = done; });
        assertArrayEquals(DATA, out.toByteArray());
        assertEquals(DATA.length, progress[0]);
    }

    @Test public void truncatedAndOversizedDownloadsFail() throws Exception {
        for (long length : new long[] {DATA.length - 1, DATA.length + 1}) {
            try {
                OrbitAppUpdater.copyVerifiedApk(new ByteArrayInputStream(DATA),
                        new ByteArrayOutputStream(), length, digest(DATA), null);
                fail("Expected size rejection");
            } catch (IOException expected) { }
        }
    }

    @Test public void mismatchedDigestFails() throws Exception {
        try {
            OrbitAppUpdater.copyVerifiedApk(new ByteArrayInputStream(DATA),
                    new ByteArrayOutputStream(), DATA.length, digest(new byte[] {9}), null);
            fail("Expected digest rejection");
        } catch (DigestException expected) { }
    }

    @Test public void storageFailurePropagates() throws Exception {
        OutputStream full = new OutputStream() {
            @Override public void write(int value) throws IOException { throw new IOException("storage full"); }
        };
        try {
            OrbitAppUpdater.copyVerifiedApk(new ByteArrayInputStream(DATA), full,
                    DATA.length, digest(DATA), null);
            fail("Expected storage failure");
        } catch (IOException expected) { assertEquals("storage full", expected.getMessage()); }
    }

    @Test public void noProgressReadFails() throws Exception {
        ByteArrayInputStream stalled = new ByteArrayInputStream(DATA) {
            @Override public int read(byte[] buffer, int offset, int length) { return 0; }
        };
        try {
            OrbitAppUpdater.copyVerifiedApk(stalled, new ByteArrayOutputStream(),
                    DATA.length, digest(DATA), null);
            fail("Expected no-progress rejection");
        } catch (IOException expected) { }
    }
}

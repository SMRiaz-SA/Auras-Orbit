package android.content;

import android.content.pm.ApplicationInfo;
import java.io.File;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ContextApplicationInfoTest {
    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test public void contextProvidesApplicationMetadata() throws Exception {
        File baseDir = temporaryFolder.newFolder();
        Context context = new Context(baseDir);
        ApplicationInfo info = context.getApplicationInfo();
        assertNotNull(info);
        assertEquals(context.getPackageName(), info.packageName);
        assertEquals(baseDir.getAbsolutePath(), info.dataDir);
        assertSame(info, context.getApplicationInfo());
    }

    @Test public void wrapperDelegatesApplicationMetadataToBase() throws Exception {
        Context base = new Context(temporaryFolder.newFolder());
        ContextWrapper wrapper = new ContextWrapper(base);
        assertSame(base.getApplicationInfo(), wrapper.getApplicationInfo());
    }
}

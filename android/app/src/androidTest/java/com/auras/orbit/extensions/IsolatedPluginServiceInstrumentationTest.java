package com.auras.orbit.extensions;

import android.content.Context;
import android.os.Build;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction21c;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableStringReference;
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public final class IsolatedPluginServiceInstrumentationTest {
    @Test public void excessRegistrationRemainsRejectedEvenWhenPluginCatchesFailure() {
        com.lagradost.cloudstream3.plugins.BasePlugin owner =
                new com.lagradost.cloudstream3.plugins.BasePlugin() { };
        IsolatedPluginRegistration capture = IsolatedPluginRegistration.begin(owner);
        try {
            for (int i = 0; i < IsolatedPluginRegistration.MAX_PROVIDERS; i++) {
                assertTrue(IsolatedPluginRegistration.captureProvider(owner,
                        new com.lagradost.cloudstream3.MainAPI() { }));
            }
            try {
                IsolatedPluginRegistration.captureProvider(owner, new com.lagradost.cloudstream3.MainAPI() { });
                fail("Excess provider admitted");
            } catch (IllegalStateException expected) { }
            try {
                capture.providers();
                fail("Overflow must invalidate the entire registration");
            } catch (UnsupportedOperationException expected) { }
        } finally { IsolatedPluginRegistration.end(); }
    }
    @Test public void malformedCapabilityParcelIsDenied() throws Exception {
        android.os.Parcel input = android.os.Parcel.obtain();
        android.os.Parcel reply = android.os.Parcel.obtain();
        try (IsolatedHttpsCapability capability = new IsolatedHttpsCapability(
                java.util.Collections.emptySet(), "nonce", android.os.Process.myUid(),
                android.os.SystemClock.elapsedRealtime() + 10000)) {
            input.writeInterfaceToken("wrong-interface");
            input.setDataPosition(0);
            org.junit.Assert.assertTrue(capability.onTransact(IsolatedHttpsCapability.GET, input, reply, 0));
            reply.setDataPosition(0);
            reply.readException();
            org.junit.Assert.assertEquals(-1, reply.readInt());
        } finally {
            input.recycle();
            reply.recycle();
        }
    }
    private static final String ENTRY = "fixture.IsolatedPlugin";
    private static final String PLUGIN = "Lfixture/IsolatedPlugin;";
    private static final String PROVIDER = "Lfixture/IsolatedProvider;";
    private static final String BASE = "Lcom/lagradost/cloudstream3/plugins/BasePlugin;";
    private static final String API = "Lcom/lagradost/cloudstream3/MainAPI;";

    @Test public void syntheticPluginRegistersOnlyInsideSeparateUidAndRejectsWrongDigest() throws Exception {
        assumeTrue(com.auras.orbit.BuildConfig.CS3_ACCEPTANCE_BUILD && Build.VERSION.SDK_INT >= 29);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File file = File.createTempFile("orbit-isolation-fixture-", ".cs3", context.getCacheDir());
        try {
            try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(file))) {
                out.putNextEntry(new ZipEntry("manifest.json"));
                out.write(("{\"pluginClassName\":\"" + ENTRY
                        + "\",\"requiresResources\":false}").getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
                out.putNextEntry(new ZipEntry("classes.dex"));
                out.write(fixtureDex());
                out.closeEntry();
            }
            StringBuilder sha = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file.toPath())))
                sha.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            JSONObject result = IsolatedPluginClient.probe(context, file, sha.toString(), ENTRY, "", 0, 20_000);
            assertTrue(result.getBoolean("ok"));
            assertEquals(1, result.getJSONArray("providers").length());
            assertEquals("Isolated fixture", result.getJSONArray("providers").getJSONObject(0).getString("name"));
            JSONObject rejected = IsolatedPluginClient.probe(context, file,
                    String.join("", Collections.nCopies(64, "0")), ENTRY, "", 0, 20_000);
            assertFalse(rejected.getBoolean("ok"));
            // The host registration service has not received the isolated provider.
            for (com.lagradost.cloudstream3.MainAPI api :
                    com.lagradost.cloudstream3.APIHolder.INSTANCE.getAllProviders())
                assertNotEquals("Isolated fixture", api.getName());
        } finally {
            assertTrue(file.delete() || !file.exists());
        }
    }

    private static byte[] fixtureDex() throws Exception {
        ImmutableMethod pluginInit = constructor(PLUGIN, BASE, false);
        ImmutableMethod providerInit = constructor(PROVIDER, API, true);
        ImmutableMethod load = new ImmutableMethod(PLUGIN, "load", Collections.emptyList(), "V",
                AccessFlags.PUBLIC.getValue(), Collections.emptySet(), Collections.emptySet(),
                new ImmutableMethodImplementation(2, Arrays.asList(
                        new ImmutableInstruction21c(Opcode.NEW_INSTANCE, 0,
                                new com.android.tools.smali.dexlib2.immutable.reference.ImmutableTypeReference(PROVIDER)),
                        new ImmutableInstruction35c(Opcode.INVOKE_DIRECT, 1, 0,0,0,0,0,
                                ref(PROVIDER, "<init>", "V")),
                        new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 2, 1,0,0,0,0,
                                ref(BASE, "registerMainAPI", "V", API)),
                        new ImmutableInstruction10x(Opcode.RETURN_VOID)),
                        Collections.emptyList(), Collections.emptyList()));
        ImmutableClassDef plugin = new ImmutableClassDef(PLUGIN, AccessFlags.PUBLIC.getValue(), BASE,
                Collections.emptyList(), null, Collections.emptySet(), Collections.emptyList(),
                Arrays.asList(pluginInit, load));
        ImmutableClassDef provider = new ImmutableClassDef(PROVIDER, AccessFlags.PUBLIC.getValue(), API,
                Collections.emptyList(), null, Collections.emptySet(), Collections.emptyList(),
                Collections.singletonList(providerInit));
        MemoryDataStore store = new MemoryDataStore();
        try {
            DexPool.writeTo(store, new ImmutableDexFile(Opcodes.forApi(26), Arrays.asList(plugin,provider)));
            return store.getData();
        } finally { store.close(); }
    }

    private static ImmutableMethod constructor(String owner, String parent, boolean named) {
        java.util.List<com.android.tools.smali.dexlib2.iface.instruction.Instruction> instructions = new java.util.ArrayList<>();
        int self = named ? 1 : 0;
        instructions.add(new ImmutableInstruction35c(Opcode.INVOKE_DIRECT, 1, self,0,0,0,0,
                ref(parent,"<init>","V")));
        if (named) {
            instructions.add(new ImmutableInstruction21c(Opcode.CONST_STRING,0,
                    new ImmutableStringReference("Isolated fixture")));
            instructions.add(new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL,2,1,0,0,0,0,
                    ref(parent,"setName","V","Ljava/lang/String;")));
        }
        instructions.add(new ImmutableInstruction10x(Opcode.RETURN_VOID));
        return new ImmutableMethod(owner,"<init>",Collections.emptyList(),"V",
                AccessFlags.PUBLIC.getValue() | AccessFlags.CONSTRUCTOR.getValue(),
                Collections.emptySet(),Collections.emptySet(),
                new ImmutableMethodImplementation(named ? 2 : 1,instructions,
                        Collections.emptyList(),Collections.emptyList()));
    }

    private static ImmutableMethodReference ref(String owner,String name,String result,String... parameters) {
        return new ImmutableMethodReference(owner,name,Arrays.asList(parameters),result);
    }
}

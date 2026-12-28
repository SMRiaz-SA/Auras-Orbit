package com.auras.orbit.extensions;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import dalvik.system.InMemoryDexClassLoader;
import com.lagradost.cloudstream3.MainAPI;
import com.lagradost.cloudstream3.plugins.BasePlugin;
import com.lagradost.cloudstream3.plugins.Plugin;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Disposable Android isolated-UID qualification worker. One archive, one request,
 * no host profile, no privileged network/storage/settings callbacks and no file path
 * supplied by plugin code. Output is untrusted diagnostic data, never registration.
 */
public final class IsolatedPluginService extends Service {
    static final String REQUEST = "com.auras.orbit.isolated.Request.v1";
    static final String RESULT = "com.auras.orbit.isolated.Result.v1";
    static final int CALL = IBinder.FIRST_CALL_TRANSACTION;
    static final int MAX_ARCHIVE = 32 * 1024 * 1024;
    static final int MAX_EXPANDED = 48 * 1024 * 1024;
    static final int MAX_RESULT_CHARS = 64 * 1024;
    private final AtomicBoolean consumed = new AtomicBoolean();

    private final Binder endpoint = new Binder() {
        @Override protected boolean onTransact(int code, Parcel input, Parcel reply, int flags)
                throws RemoteException {
            if (code != CALL) return super.onTransact(code, input, reply, flags);
            // Reject oversized parcels before allocating strings or adopting an FD.
            if (input.dataSize() > 8192) throw new SecurityException("Isolated request exceeds budget");
            input.enforceInterface(REQUEST);
            if (android.os.Build.VERSION.SDK_INT < 29) throw new SecurityException("Unsupported isolated worker API");
            final int hostUid = Binder.getCallingUid();
            if (!isolatedFrom(hostUid) || !consumed.compareAndSet(false, true))
                throw new SecurityException("Isolated worker admission rejected");
            final IBinder callback = input.readStrongBinder();
            final IBinder capability = input.readStrongBinder();
            final String nonce = input.readString(), digest = input.readString(), entry = input.readString();
            final String query = input.readString();
            final int index = input.readInt();
            final ParcelFileDescriptor archive = ParcelFileDescriptor.CREATOR.createFromParcel(input);
            final String operation = input.dataAvail() == 0 ? "probe" : input.readString();
            final String argument = input.dataAvail() == 0 ? "" : input.readString();
            if (archive == null) throw new SecurityException("Archive handle required");
            if (callback == null || capability == null || nonce == null || !nonce.matches("[0-9a-f]{32}")
                    || digest == null || !digest.matches("[0-9a-f]{64}")
                    || entry == null || entry.length() > 512
                    || !entry.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
                    || query == null || query.length() > 256 || index < 0 || index >= 16
                    || operation == null || !(operation.equals("probe") || operation.equals("search")
                        || operation.equals("details") || operation.equals("home") || operation.equals("links"))
                    || argument == null || argument.length() > 2048
                    || input.dataAvail() != 0) {
                try { archive.close(); } catch (IOException ignored) { }
                throw new SecurityException("Invalid isolated worker request");
            }
            try {
                Thread runner = new Thread(() -> execute(archive, callback, capability, nonce, digest, entry, query, index, operation, argument),
                        "orbit-isolated-plugin");
                runner.start();
            } catch (RuntimeException | Error failed) {
                try { archive.close(); } catch (IOException ignored) { }
                throw failed;
            }
            return true;
        }
    };

    private boolean isolatedFrom(int hostUid) {
        return android.os.Build.VERSION.SDK_INT >= 29
                && IsolatedPluginRegistration.isWorkerProcess(getPackageName())
                && android.os.Process.myUid() != hostUid
                && hostUid == getApplicationInfo().uid
                && checkSelfPermission(android.Manifest.permission.INTERNET)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @Override public IBinder onBind(Intent intent) {
        return isolatedFrom(getApplicationInfo().uid) ? endpoint : null;
    }

    @Override public boolean onUnbind(Intent intent) {
        // The service is disposable; no plugin thread or static state may be reused.
        if (isolatedFrom(getApplicationInfo().uid)) android.os.Process.killProcess(android.os.Process.myPid());
        return false;
    }

    @androidx.annotation.RequiresApi(29)
    private void execute(ParcelFileDescriptor archive, IBinder callback, IBinder capability, String nonce, String digest,
            String entry, String query, int index, String operation, String argument) {
        String result;
        try {
            byte[] bytes;
            try (InputStream source = new ParcelFileDescriptor.AutoCloseInputStream(archive)) {
                bytes = readBounded(source, MAX_ARCHIVE);
            }
            if (!digest.equals(hex(MessageDigest.getInstance("SHA-256").digest(bytes))))
                throw new SecurityException("Archive digest mismatch");
            com.lagradost.cloudstream3.MainActivityKt.installIsolatedBrokerTransport(
                    new IsolatedHttpsTransport(capability, nonce));
            JSONObject output = runArchive(bytes, entry, query, index, operation, argument);
            output.put("ok", true);
            result = output.toString();
            if (result.length() > MAX_RESULT_CHARS) throw new IOException("Result exceeds budget");
        } catch (Exception | LinkageError failure) {
            // Do not return plugin exception messages, paths, credentials or stack traces.
            result = "{\"ok\":false,\"error\":\"ISOLATED_EXECUTION_REJECTED\"}";
        }
        Parcel response = Parcel.obtain();
        try {
            response.writeInterfaceToken(RESULT);
            response.writeString(nonce);
            response.writeInt(android.os.Process.myUid());
            response.writeString(result);
            callback.transact(CALL, response, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException hostGone) {
            // Caller is gone. No results or credentials are persisted.
        } finally { response.recycle(); }
    }

    @androidx.annotation.RequiresApi(27)
    private JSONObject runArchive(byte[] archive, String entryClass, String query, int index,
                                  String operation, String argument) throws Exception {
        TreeMap<Integer, ByteBuffer> dex = new TreeMap<>();
        HashSet<String> names = new HashSet<>();
        JSONObject manifest = null;
        int expanded = 0, entries = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (++entries > 256 || name.length() > 256 || !names.add(name))
                    throw new IOException("Archive entry budget or duplicate");
                byte[] data = readBounded(zip, MAX_EXPANDED - expanded);
                expanded += data.length;
                if (name.equals("manifest.json")) {
                    if (data.length > 64 * 1024) throw new IOException("Manifest budget");
                    manifest = new JSONObject(new String(data, StandardCharsets.UTF_8));
                } else if (name.matches("classes([2-9]|[1-9][0-9])?\\.dex")) {
                    int ordinal = name.equals("classes.dex") ? 1 :
                            Integer.parseInt(name.substring(7, name.length() - 4));
                    if (ordinal > 8 || data.length == 0 || dex.put(ordinal, ByteBuffer.wrap(data)) != null)
                        throw new IOException("DEX budget");
                }
                zip.closeEntry();
            }
        }
        if (manifest == null || manifest.optBoolean("requiresResources", false)
                || !entryClass.equals(manifest.optString("pluginClassName")) || dex.isEmpty())
            throw new IOException("Unsupported or inconsistent plugin manifest");
        int expected = 1;
        for (Map.Entry<Integer, ByteBuffer> item : dex.entrySet())
            if (item.getKey() != expected++) throw new IOException("Non-contiguous DEX entries");
        ClassLoader loader = new InMemoryDexClassLoader(dex.values().toArray(new ByteBuffer[0]),
                getClassLoader());
        Class<?> pluginClass = Class.forName(entryClass, false, loader);
        if (pluginClass.getClassLoader() != loader || !BasePlugin.class.isAssignableFrom(pluginClass))
            throw new SecurityException("Plugin entry point is not owned by transferred archive");
        BasePlugin plugin;
        try { plugin = (BasePlugin) pluginClass.getDeclaredConstructor().newInstance(); }
        catch (ReflectiveOperationException failed) { throw new IOException("Plugin construction failed"); }
        IsolatedPluginRegistration capture = IsolatedPluginRegistration.begin(plugin);
        try {
            try {
                if (plugin instanceof Plugin) ((Plugin) plugin).load(this);
                else plugin.load();
            } catch (Throwable failed) {
                if (failed instanceof VirtualMachineError) throw (VirtualMachineError) failed;
                throw new IOException("Plugin load failed");
            }
        } finally { IsolatedPluginRegistration.end(); }
        java.util.List<MainAPI> providers = capture.providers();
        JSONArray descriptors = new JSONArray();
        try {
            for (MainAPI provider : providers) {
                String name = provider.getName();
                if (name == null || name.isEmpty() || name.length() > 256)
                    throw new IOException("Invalid provider descriptor");
                descriptors.put(new JSONObject().put("name", name)
                        .put("home", provider.getHasMainPage())
                        .put("quickSearch", provider.getHasQuickSearch()));
            }
            JSONObject result = new JSONObject().put("providers", descriptors);
            if (!operation.equals("probe")) {
                if (index >= providers.size()) throw new IOException("Provider index unavailable");
                result.put("result", IsolatedProductionOperations.execute(providers.get(index), operation, argument));
            } else if (!query.isEmpty()) {
                if (index >= providers.size()) throw new IOException("Provider index unavailable");
                result.put("search", IsolatedProviderOperations.search(providers.get(index), query));
            }
            return result;
        } finally {
            try { plugin.beforeUnload(); }
            catch (Throwable failure) {
                if (failure instanceof VirtualMachineError) throw (VirtualMachineError) failure;
            }
        }
    }

    static byte[] readBounded(InputStream source, int limit) throws IOException {
        if (limit < 0) throw new IOException("Invalid byte budget");
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(limit, 8192));
        byte[] buffer = new byte[8192];
        for (;;) {
            int count = source.read(buffer);
            if (count < 0) return output.toByteArray();
            if (count == 0 || count > limit - output.size()) throw new IOException("Byte budget exceeded");
            output.write(buffer, 0, count);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) result.append(Character.forDigit((b >>> 4) & 15, 16))
                .append(Character.forDigit(b & 15, 16));
        return result.toString();
    }
}

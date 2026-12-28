package com.auras.orbit.extensions;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Host side of the disposable, explicitly requested isolated qualification path. */
final class IsolatedPluginClient {
    private static final Semaphore SLOTS = new Semaphore(2);
    private IsolatedPluginClient() {}

    static JSONObject probe(Context context, File archive, String digest, String entry,
            String query, int index, long timeoutMs) throws IOException, InterruptedException {
        return probe(context, archive, digest, entry, query, index, timeoutMs, java.util.Collections.emptySet());
    }

    static JSONObject probe(Context context, File archive, String digest, String entry,
            String query, int index, long timeoutMs, java.util.Set<String> grantedOrigins)
            throws IOException, InterruptedException {
        if (Build.VERSION.SDK_INT < 29) throw new IOException("Isolated instance binding requires API 29");
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("Isolated probe must run off UI thread");
        if (timeoutMs < 100 || timeoutMs > 30_000 || query == null || query.length() > 256
                || index < 0 || index >= 16 || digest == null || !digest.matches("[0-9a-f]{64}")
                || entry == null || entry.length() > 512
                || !entry.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
                || !archive.isFile() || archive.length() <= 0
                || archive.length() > IsolatedPluginService.MAX_ARCHIVE)
            throw new IOException("Invalid isolated probe");
        if (!SLOTS.tryAcquire()) throw new IOException("Isolated probe capacity reached");
        try {
            return probeBound(context.getApplicationContext(), archive, digest, entry, query, index, timeoutMs, grantedOrigins, "probe", "", "");
        } finally { SLOTS.release(); }
    }

    static JSONObject operation(Context context, File archive, String digest, String entry,
            int index, String operation, String argument, String expectedName, Set<String> origins)
            throws IOException, InterruptedException {
        if (!(operation.equals("search") || operation.equals("details") || operation.equals("home")
                || operation.equals("links"))
                || argument == null || argument.length() > 2048 || index < 0 || index >= 16
                || !digest.matches("[0-9a-f]{64}") || !entry.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
            throw new IOException("Invalid isolated operation");
        if (Build.VERSION.SDK_INT < 29 || Looper.myLooper() == Looper.getMainLooper())
            throw new IOException("Isolated operations require API 29 and a worker thread");
        if (!archive.isFile() || archive.length() <= 0 || archive.length() > IsolatedPluginService.MAX_ARCHIVE)
            throw new IOException("Invalid isolated archive");
        if (!SLOTS.tryAcquire()) throw new IOException("Isolated capacity reached");
        try {
            return probeBound(context.getApplicationContext(), archive, digest, entry, "", index,
                    30_000, origins, operation, argument, expectedName);
        } finally { SLOTS.release(); }
    }

    @androidx.annotation.RequiresApi(29)
    private static JSONObject probeBound(Context context, File archive, String digest, String entry,
            String query, int index, long timeoutMs, java.util.Set<String> grantedOrigins,
            String operation, String argument, String expectedName)
            throws IOException, InterruptedException {
        final int hostUid = android.os.Process.myUid();
        final String nonce = UUID.randomUUID().toString().replace("-", "");
        final long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        final IsolatedHttpsCapability capability = new IsolatedHttpsCapability(grantedOrigins, nonce, hostUid, deadline);
        CountDownLatch connected = new CountDownLatch(1), finished = new CountDownLatch(1);
        AtomicReference<IBinder> worker = new AtomicReference<>();
        AtomicReference<String> response = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean accepting = new java.util.concurrent.atomic.AtomicBoolean(true);
        Binder callback = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                if (code != IsolatedPluginService.CALL) return super.onTransact(code, data, reply, flags);
                if (data.dataSize() > 2 * IsolatedPluginService.MAX_RESULT_CHARS + 1024) return true;
                try {
                    data.enforceInterface(IsolatedPluginService.RESULT);
                    int caller = Binder.getCallingUid();
                    String identity = data.readString();
                    int reported = data.readInt();
                    String value = data.readString();
                    if (accepting.get() && caller == reported && nonce.equals(identity)
                            && value != null && value.length() <= IsolatedPluginService.MAX_RESULT_CHARS
                            && data.dataAvail() == 0 && capability.acceptsWorker(caller)
                            && response.compareAndSet(null, value)) finished.countDown();
                } catch (RuntimeException malformed) {
                    // A malformed one-way callback must not crash a host Binder thread.
                }
                return true;
            }
        };
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                if (accepting.get()) worker.set(service);
                connected.countDown();
            }
            @Override public void onServiceDisconnected(ComponentName name) { disconnected(); }
            @Override public void onBindingDied(ComponentName name) { disconnected(); }
            @Override public void onNullBinding(ComponentName name) { disconnected(); }
            private void disconnected() {
                worker.set(null);
                connected.countDown();
                finished.countDown();
            }
        };
        boolean bound = false;
        IBinder remote = null;
        IBinder.DeathRecipient death = finished::countDown;
        try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(archive, ParcelFileDescriptor.MODE_READ_ONLY)) {
            bound = context.bindIsolatedService(new Intent(context, IsolatedPluginService.class),
                    Context.BIND_AUTO_CREATE, "probe_" + nonce, Runnable::run, connection);
            if (!bound || !await(connected, deadline) || (remote = worker.get()) == null)
                throw new IOException("Isolated service unavailable");
            remote.linkToDeath(death, 0);
            Parcel request = Parcel.obtain();
            try {
                request.writeInterfaceToken(IsolatedPluginService.REQUEST);
                request.writeStrongBinder(callback);
                request.writeStrongBinder(capability);
                request.writeString(nonce);
                request.writeString(digest);
                request.writeString(entry);
                request.writeString(query);
                request.writeInt(index);
                fd.writeToParcel(request, 0);
                request.writeString(operation);
                request.writeString(argument);
                if (!remote.transact(IsolatedPluginService.CALL, request, null, IBinder.FLAG_ONEWAY))
                    throw new IOException("Isolated service rejected transfer");
            } finally { request.recycle(); }
            if (!await(finished, deadline) || response.get() == null)
                throw new IOException("Isolated service timed out or disconnected");
            if (operation.equals("probe")) return validateResponse(response.get(), !query.isEmpty());
            checkJsonStructure(response.get());
            JSONObject decoded = new JSONObject(response.get());
            if (!decoded.optBoolean("ok", false)) throw new IOException("Isolated operation rejected");
            JSONObject descriptors = validateResponse(response.get(), false);
            JSONArray providers = descriptors.getJSONArray("providers");
            if (index >= providers.length() || !expectedName.equals(providers.getJSONObject(index).getString("name")))
                throw new IOException("Isolated provider identity changed");
            return decoded.getJSONObject("result");
        } catch (JSONException malformed) {
            throw new IOException("Malformed isolated operation response", malformed);
        } catch (RemoteException | RuntimeException failed) {
            throw new IOException("Isolated service call failed", failed);
        } finally {
            accepting.set(false);
            capability.close();
            if (remote != null) {
                try { remote.unlinkToDeath(death, 0); } catch (RuntimeException ignored) { }
            }
            if (bound) {
                try { context.unbindService(connection); } catch (RuntimeException ignored) { }
            }
        }
    }

    private static boolean await(CountDownLatch latch, long deadline) throws InterruptedException {
        long remaining = deadline - SystemClock.elapsedRealtime();
        return remaining > 0 && latch.await(remaining, TimeUnit.MILLISECONDS);
    }

    static JSONObject validateResponse(String raw, boolean searchRequested) throws IOException {
        if (raw == null || raw.length() > IsolatedPluginService.MAX_RESULT_CHARS)
            throw new IOException("Invalid isolated result");
        checkJsonStructure(raw);
        try {
            JSONObject decoded = new JSONObject(raw);
            if (!decoded.optBoolean("ok", false))
                return new JSONObject().put("ok", false).put("error", "ISOLATED_EXECUTION_REJECTED");
            JSONArray providers = decoded.getJSONArray("providers");
            if (providers.length() > 16) throw new IOException("Provider result budget");
            JSONArray safeProviders = new JSONArray();
            for (int i=0; i<providers.length(); i++) {
                JSONObject provider = providers.getJSONObject(i);
                safeProviders.put(new JSONObject().put("name", name(provider))
                        .put("home", provider.getBoolean("home"))
                        .put("quickSearch", provider.getBoolean("quickSearch")));
            }
            JSONObject safe = new JSONObject().put("ok", true).put("providers", safeProviders);
            if (searchRequested) {
                JSONArray rows = decoded.getJSONArray("search");
                if (rows.length() > 32) throw new IOException("Search result budget");
                JSONArray safeRows = new JSONArray();
                for (int i=0; i<rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    String type = row.getString("type");
                    if (type.length() > 40 || !type.matches("[A-Za-z0-9_]*"))
                        throw new IOException("Invalid result type");
                    safeRows.put(new JSONObject().put("name", name(row)).put("type", type));
                }
                safe.put("search", safeRows);
            }
            return safe;
        } catch (JSONException malformed) { throw new IOException("Malformed isolated result", malformed); }
    }

    /** Bound nesting before the host JSON parser sees untrusted worker data. */
    private static void checkJsonStructure(String raw) throws IOException {
        char[] stack = new char[8];
        int depth = 0;
        boolean quoted = false, escaped = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (quoted) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
                else if (c < 32) throw new IOException("Invalid JSON control character");
            } else if (c == '"') quoted = true;
            else if (c == '\'' || c == '/' || c == '#' || c == '=' || c == ';')
                throw new IOException("Unsupported JSON syntax");
            else if (c == '{' || c == '[') {
                if (depth == stack.length) throw new IOException("JSON nesting exceeds budget");
                stack[depth++] = c;
            } else if (c == '}' || c == ']') {
                if (depth == 0 || stack[--depth] != (c == '}' ? '{' : '['))
                    throw new IOException("Invalid JSON structure");
            }
        }
        if (depth != 0 || quoted || escaped) throw new IOException("Incomplete JSON result");
    }

    private static String name(JSONObject row) throws JSONException, IOException {
        String name = row.getString("name");
        if (name.length() < 1 || name.length() > 256) throw new IOException("Invalid result name");
        return name;
    }
}

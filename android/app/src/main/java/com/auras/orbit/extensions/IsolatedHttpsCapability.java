package com.auras.orbit.extensions;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import com.lagradost.cloudstream3.MainActivityKt;

/** A revocable, session-bound public HTTPS GET capability. No ambient cookies or credentials. */
final class IsolatedHttpsCapability extends Binder implements AutoCloseable {
    static final String TOKEN = "com.auras.orbit.isolated.Https.v1";
    static final int GET = IBinder.FIRST_CALL_TRANSACTION;
    static final int MAX_BODY = 128 * 1024;
    private static final int MAX_REQUESTS = 8;
    private final Set<String> origins;
    private final String nonce;
    private final int hostUid;
    private final long deadline;
    private final AtomicInteger attempts = new AtomicInteger();
    private final AtomicInteger workerUid = new AtomicInteger(-1);
    private final Semaphore slot = new Semaphore(1);
    private final OkHttpClient client = MainActivityKt.newIsolatedCapabilityClient();
    private boolean closed;
    private Call active;

    IsolatedHttpsCapability(Set<String> grantedOrigins, String nonce, int hostUid, long deadline) {
        this.origins = normalizeOrigins(grantedOrigins);
        this.nonce = nonce;
        this.hostUid = hostUid;
        this.deadline = deadline;
    }

    static Set<String> normalizeOrigins(Set<String> raw) {
        if (raw == null || raw.size() > 16) throw new IllegalArgumentException("Origin grant budget");
        HashSet<String> valid = new HashSet<>();
        for (String origin : raw) {
            if (origin == null || origin.length() > 300) throw new IllegalArgumentException("Invalid origin grant");
            HttpUrl url = HttpUrl.get(origin);
            if (!validTarget(url) || !url.encodedPath().equals("/") || url.query() != null)
                throw new IllegalArgumentException("Grant must be an exact public HTTPS origin");
            valid.add("https://" + url.host());
        }
        return Collections.unmodifiableSet(valid);
    }

    private static boolean validTarget(HttpUrl url) {
        return url.isHttps() && url.port() == 443 && url.username().isEmpty()
                && url.password().isEmpty() && url.fragment() == null
                && url.host().matches("[a-z0-9-]+(\\.[a-z0-9-]+)+")
                && !url.host().matches("[0-9.]+");
    }

    static boolean permits(Set<String> origins, String raw) {
        if (raw == null || raw.length() > 4096) return false;
        try {
            HttpUrl url = HttpUrl.get(raw);
            return validTarget(url) && origins.contains("https://" + url.host());
        } catch (IllegalArgumentException invalid) { return false; }
    }

    boolean acceptsWorker(int uid) {
        if (uid == hostUid || uid <= 0) return false;
        return workerUid.compareAndSet(-1, uid) || workerUid.get() == uid;
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code != GET) return super.onTransact(code, data, reply, flags);
        if (reply == null || (flags & IBinder.FLAG_ONEWAY) != 0) return false;
        if (data.dataSize() > 12 * 1024) { deny(reply); return true; }
        final String identity, url;
        try {
            data.enforceInterface(TOKEN);
            identity = data.readString();
            url = data.readString();
        } catch (RuntimeException malformed) {
            deny(reply);
            return true;
        }
        int caller = Binder.getCallingUid();
        if (!nonce.equals(identity) || data.dataAvail() != 0 || !acceptsWorker(caller)
                || attempts.getAndIncrement() >= MAX_REQUESTS
                || !permits(origins, url) || !slot.tryAcquire()) { deny(reply); return true; }

        Call call = null;
        long callerIdentity = Binder.clearCallingIdentity();
        try {
            long remaining = deadline - SystemClock.elapsedRealtime();
            synchronized (this) {
                if (closed || remaining < 100) { deny(reply); return true; }
                Request request = new Request.Builder().url(url).get()
                        .header("User-Agent", "Auras-Orbit-Isolated/1").build();
                call = client.newCall(request);
                call.timeout().timeout(Math.min(remaining, 10_000L), TimeUnit.MILLISECONDS);
                active = call;
            }
            try (Response response = call.execute()) {
                if (response.isRedirect() || response.code() < 200 || response.code() > 599)
                    throw new IOException("Unsupported broker response");
                ResponseBody body = response.body();
                byte[] bytes = body == null ? new byte[0] :
                        IsolatedPluginService.readBounded(body.byteStream(), MAX_BODY);
                String type = response.header("Content-Type", "application/octet-stream");
                if (type == null || type.length() > 256 || type.contains("\r") || type.contains("\n"))
                    throw new IOException("Invalid content type");
                synchronized (this) {
                    if (closed || SystemClock.elapsedRealtime() >= deadline) { deny(reply); return true; }
                    reply.writeNoException();
                    reply.writeInt(response.code());
                    reply.writeString(type);
                    reply.writeByteArray(bytes);
                }
            }
        } catch (IOException | RuntimeException failed) {
            deny(reply);
        } finally {
            synchronized (this) { if (active == call) active = null; }
            Binder.restoreCallingIdentity(callerIdentity);
            slot.release();
        }
        return true;
    }

    private static void deny(Parcel reply) {
        reply.setDataSize(0);
        reply.setDataPosition(0);
        reply.writeNoException();
        reply.writeInt(-1);
    }

    @Override public synchronized void close() {
        closed = true;
        if (active != null) active.cancel();
        client.connectionPool().evictAll();
    }
}

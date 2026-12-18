package com.auras.orbit.extensions;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.io.IOException;
import java.util.Locale;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Worker-side adapter: never initiates a network connection of its own. */
final class IsolatedHttpsTransport implements Interceptor {
    private final IBinder capability;
    private final String nonce;
    IsolatedHttpsTransport(IBinder capability, String nonce) {
        this.capability = capability;
        this.nonce = nonce;
    }

    @Override public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        if (!request.method().equals("GET") || request.body() != null)
            throw new IOException("Isolated capability supports GET only");
        for (String name : request.headers().names()) {
            String key = name.toLowerCase(Locale.ROOT);
            if (!key.equals("accept") && !key.equals("user-agent")
                    && !key.equals("accept-language") && !key.equals("accept-encoding"))
                throw new IOException("Isolated capability does not forward custom headers");
        }
        Parcel input = Parcel.obtain(), reply = Parcel.obtain();
        try {
            input.writeInterfaceToken(IsolatedHttpsCapability.TOKEN);
            input.writeString(nonce);
            input.writeString(request.url().toString());
            if (!capability.transact(IsolatedHttpsCapability.GET, input, reply, 0))
                throw new IOException("Isolated HTTPS capability unavailable");
            reply.readException();
            int code = reply.readInt();
            if (code < 200 || code > 599) throw new IOException("Isolated HTTPS request denied");
            String type = reply.readString();
            byte[] bytes = reply.createByteArray();
            if (type == null || type.length() > 256 || bytes == null
                    || bytes.length > IsolatedHttpsCapability.MAX_BODY || reply.dataAvail() != 0)
                throw new IOException("Invalid isolated HTTPS response");
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(code).message("Isolated HTTPS capability")
                    .header("Content-Type", type)
                    .body(ResponseBody.create(MediaType.parse(type), bytes)).build();
        } catch (RemoteException | RuntimeException failed) {
            throw new IOException("Isolated HTTPS capability failed", failed);
        } finally { input.recycle(); reply.recycle(); }
    }
}

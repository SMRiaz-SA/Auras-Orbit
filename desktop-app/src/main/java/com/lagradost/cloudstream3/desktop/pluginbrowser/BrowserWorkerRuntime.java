package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Host-provisioned ordinary worker runtime. No plugin controls binary discovery. */
public final class BrowserWorkerRuntime {
    private BrowserWorkerRuntime() {}
    private static volatile SharedBrowserProfile cookieOwner;

    public static boolean hasCookieProfile(){return cookieOwner!=null;}
    public static java.util.List<InlineBrowserSession.NativeCookie> getCookies(String url) throws IOException {
        var owner=cookieOwner;
        if(owner==null)return null;
        var controller=owner.existingCookieController();
        if(controller==null)return java.util.List.of();
        var root=new com.fasterxml.jackson.databind.ObjectMapper().readTree(controller.cookieJson(url));
        if(root==null||!root.path("cookies").isArray())throw new IOException("Invalid native cookie metadata");
        var result=new java.util.ArrayList<InlineBrowserSession.NativeCookie>();
        for(var cookie:root.path("cookies")){
            if(cookie.hasNonNull("partitionKey")||cookie.path("partitionKeyOpaque").asBoolean(false))continue;
            if(!cookie.path("name").isTextual()||!cookie.path("value").isTextual()||
               !cookie.path("domain").isTextual()||!cookie.path("path").isTextual()||
               !cookie.path("expires").isNumber()||!cookie.path("session").isBoolean()||
               !cookie.path("secure").isBoolean()||!cookie.path("httpOnly").isBoolean())
                throw new IOException("Invalid native cookie record");
            int sameSite=switch(cookie.path("sameSite").asText("")){
                case "None"->0;case "Lax"->1;case "Strict"->2;default->-1;
            };
            result.add(new InlineBrowserSession.NativeCookie(cookie.path("name").textValue(),cookie.path("value").textValue(),
                cookie.path("domain").textValue(),cookie.path("path").textValue(),
                (long)(cookie.path("expires").doubleValue()*1000),cookie.path("secure").booleanValue(),
                cookie.path("httpOnly").booleanValue(),!cookie.path("session").booleanValue(),sameSite));
        }
        return java.util.List.copyOf(result);
    }
    public static void setCookie(InlineBrowserSession.NativeCookie cookie,boolean delete) throws IOException {
        var owner=cookieOwner;
        if(owner==null)throw new IOException("Native cookie profile is closed");
        owner.cookieController().setNativeCookie(cookie,delete);
    }
    public static boolean hasCookies() throws IOException {
        var owner=cookieOwner;
        if(owner==null)return false;
        var controller=owner.existingCookieController();
        return controller!=null&&controller.hasNativeCookies();
    }
    public static boolean clearCookies(boolean sessionOnly) throws IOException {
        var owner=cookieOwner;
        if(owner==null)return false;
        var controller=owner.existingCookieController();
        return controller!=null&&controller.clearNativeCookies(sessionOnly);
    }

    // Use the same stable manifest identity as ExtensionLoader, rather than
    // archive content hashes that would discard browser state on every update.
    static String profileIdentity(Path archive) throws IOException {
        String identity;
        try(var zip=new java.util.zip.ZipFile(archive.toFile())){
            var entry=zip.getEntry("manifest.json");
            if(entry==null)throw new IOException("Plugin browser identity requires manifest");
            com.fasterxml.jackson.databind.JsonNode manifest;
            try(var input=zip.getInputStream(entry)){
                byte[] data=input.readNBytes(1024*1024+1);
                if(data.length>1024*1024)throw new IOException("Plugin manifest exceeds profile identity contract");
                manifest=new com.fasterxml.jackson.databind.ObjectMapper().readTree(data);
            }
            if(manifest==null||!manifest.isObject())throw new IOException("Invalid plugin manifest");
            var key=manifest.path("internalName");
            if(!key.isTextual())key=manifest.path("name");
            if(key.isTextual())identity=key.textValue();
            else {
                String name=manifest.path("pluginClassName").asText("");
                if(!name.isEmpty())identity=name.substring(name.lastIndexOf('.')+1);
                else throw new IOException("Missing plugin identity");
            }
            if(identity.isBlank())throw new IOException("Empty plugin identity");
        }
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }

    public static void run(Path binaries, Path appData, Path pluginArchive, Consumer<Context> operation) throws IOException {
        Path verified = binaries.toRealPath();
        for (String name : new String[]{"OrbitInlineBrowserHost.exe", "WebView2Loader.dll", "OrbitWorkerHost.exe"}) {
            if (!Files.isRegularFile(verified.resolve(name), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Missing required Orbit browser binary: " + name);
        }
        Files.createDirectories(appData);
        Path work = BrowserWorkerDirectory.create();
        Handler callbacks = new Handler(Looper.getMainLooper());
        Throwable operationFailure = null;
        try (var owner=new SharedBrowserProfile(verified,work,appData,pluginArchive);
             var scope = new InlineWebViewWorkerScope(
                owner::open,
                appData, task -> {
                    if (!callbacks.post(task)) throw new java.util.concurrent.RejectedExecutionException("Android main Looper closed");
                }, (name, failure) -> System.err.println("Orbit browser " + name + ": " + failure.getClass().getSimpleName() + ": " + failure.getMessage()),
                0)) {
            cookieOwner=owner;
            try{operation.accept(scope.context());}finally{
                try { android.webkit.CookieManager.awaitPendingOperations(); }
                finally { cookieOwner=null; }
            }
        } catch (IOException | RuntimeException | Error failure) {
            operationFailure = failure;
            throw failure;
        } finally {
            callbacks.removeCallbacksAndMessages(null);
            // Session.close owns its own directory. Do not recursively delete
            // unknown data if a browser cleanup has failed.
            try {
                Files.deleteIfExists(work);
            } catch (IOException cleanup) {
                if (operationFailure != null) operationFailure.addSuppressed(cleanup);
                else throw cleanup;
            }
        }
    }
}

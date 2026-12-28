package com.lagradost.cloudstream3.desktop.pluginbrowser;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.concurrent.*;

/**
 * Host-owned client for the independent native browser process.
 * Process supervision is not an operating-system security sandbox.
 */
public final class InlineBrowserSession implements AutoCloseable {
    private static final int MAX_BYTES = 256 * 1024;
    private static final int MAX_LINE = MAX_BYTES * 2 + 16;
    private static final HexFormat HEX = HexFormat.of();
    private final Path work;
    private final Process process;
    private final ExecutorService io;
    private final InputStream input;
    private final OutputStream output;
    private volatile boolean closed;
    private final BlockingQueue<String> replies = new LinkedBlockingQueue<>();
    private final ExecutorService bridgeExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "orbit-javascript-interface"); t.setDaemon(true); return t;
    });
    private final ExecutorService interceptionExecutor=new ThreadPoolExecutor(16,16,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64),r->{
        Thread t=new Thread(r,"orbit-web-resource");t.setDaemon(true);return t;
    });
    private final java.util.concurrent.ConcurrentMap<String,ResourceTask> resourceTasks=new ConcurrentHashMap<>();
    record InterceptedResponse(String mimeType,String encoding,int statusCode,String reasonPhrase,
                               java.util.Map<String,String> responseHeaders,InputStream data) {}
    private volatile java.util.function.Function<String,InterceptedResponse> interceptor;
    private volatile java.util.function.Function<NativeResourceRequest,InterceptedResponse> requestInterceptor;
    private volatile java.util.function.Predicate<NativeResourceRequest> navigationOverride;
    void setNavigationOverride(java.util.function.Predicate<NativeResourceRequest> callback){navigationOverride=callback;}
    static void runOverrideCallback(Runnable action){RESOURCE_THREAD.set(true);try{action.run();}finally{RESOURCE_THREAD.remove();}}
    private final Thread reader;
    private final Object writeLock = new Object();
    private long navigationSequence;
    static final class NavigationToken {
        volatile boolean cancelled;
        volatile boolean finished;
        String tag; // guarded by the session writeLock
        void check() throws NavigationCancelledException {
            if (cancelled) throw new NavigationCancelledException();
        }
    }
    static final class NavigationCancelledException extends IOException {
        NavigationCancelledException() { super("Browser navigation cancelled"); }
    }
    void cancelNavigation(NavigationToken token) throws IOException {
        if (token == null) return;
        synchronized (writeLock) {
            if (token.finished || token.cancelled) return;
            token.cancelled = true;
            if (!closed && token.tag != null) sendLine("STOP " + token.tag);
        }
    }
    void stopAutonomousNavigation() throws IOException {
        synchronized (writeLock) {
            if (!closed) sendLine("STOP 0");
        }
    }
    private volatile java.util.function.Function<String,String> bridgeHandler;
    record NavigationEvent(String kind,String url,String title) {}
    private volatile java.util.function.Consumer<NavigationEvent> navigationHandler;
    void setNavigationHandler(java.util.function.Consumer<NavigationEvent> handler) {
        navigationHandler=handler;
    }
    private static final ThreadLocal<Boolean> BRIDGE_THREAD = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Boolean> RESOURCE_THREAD = ThreadLocal.withInitial(() -> false);
    static boolean inBridgeCall() { return BRIDGE_THREAD.get() || RESOURCE_THREAD.get(); }
    private final boolean networkEnabled;
    private final boolean sharedProfile;

    public InlineBrowserSession(Path trustedBinaryDirectory, Path privateWorkRoot) throws IOException {
        this(trustedBinaryDirectory, privateWorkRoot, false);
    }

    // Only trusted development worker provisioning can select this mode.
    InlineBrowserSession(Path trustedBinaryDirectory, Path privateWorkRoot, boolean networkEnabled) throws IOException {
        this(trustedBinaryDirectory,privateWorkRoot,networkEnabled,null);
    }
    InlineBrowserSession(Path trustedBinaryDirectory,Path privateWorkRoot,boolean networkEnabled,Path profile) throws IOException {
        this.networkEnabled=networkEnabled;
        sharedProfile=profile!=null;
        if(sharedProfile&&!networkEnabled)throw new IllegalArgumentException("Shared profile requires network mode");
        Path root = privateWorkRoot.toRealPath();
        Path binaries = trustedBinaryDirectory.toRealPath();
        work = Files.createTempDirectory(root, "inline-browser-");
        Process child = null;
        try {
            for (String name : new String[]{"OrbitInlineBrowserHost.exe", "WebView2Loader.dll"}) {
                Path binary = binaries.resolve(name);
                if (!Files.isRegularFile(binary, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Required browser binary unavailable");
                }
                Files.copy(binary, work.resolve(name));
            }
            ProcessBuilder builder = new ProcessBuilder(work.resolve("OrbitInlineBrowserHost.exe").toString());
            if (networkEnabled) builder.command().add("--network");
            if(sharedProfile){
                builder.command().add("--profile-hex");
                builder.command().add(HEX.formatHex(profile.toRealPath().toString().getBytes(StandardCharsets.UTF_8)));
            }
            // In a host-provisioned worker, own browser descendants in a nested job
            // so browser-profile handles are released before session cleanup.
            Path supervisor = binaries.resolve("OrbitWorkerHost.exe");
            if (!sharedProfile && Files.isRegularFile(supervisor, LinkOption.NOFOLLOW_LINKS)) {
                ProcessHandle owner = ProcessHandle.current();
                long started = owner.info().startInstant().orElseThrow().toEpochMilli();
                var command = new java.util.ArrayList<String>(java.util.List.of(
                        supervisor.toString(), Long.toString(owner.pid()), Long.toString(started), "--hex"));
                for (String argument : builder.command())
                    command.add("h" + HEX.formatHex(argument.getBytes(StandardCharsets.UTF_8)));
                builder.command(command);
            }
            child = builder
                    .directory(work.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException | RuntimeException failure) {
            if (child != null) child.destroyForcibly();
            cleanup(work);
            throw failure;
        }
        process = child;
        input = new BufferedInputStream(process.getInputStream());
        output = process.getOutputStream();
        io = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "orbit-inline-browser-io");
            t.setDaemon(true);
            return t;
        });
        reader = new Thread(this::receiveLoop, "orbit-browser-receiver");
        reader.setDaemon(true);
        reader.start();
        try {
            if (!await(replies::take, 35).equals("READY")) throw new IOException("Browser initialization failed");
        } catch (IOException failure) {
            terminate();
            throw failure;
        }
    }

    /** Loads HTML with an opaque origin, not an assigned HTTP(S) origin. */
    public synchronized void loadHtml(String html) throws IOException { loadHtml(html, null); }
    synchronized void loadHtml(String html, NavigationToken token) throws IOException {
        String result = request("LOAD", html, 35, token);
        if (!result.isEmpty()) { terminate(); throw new IOException("Unexpected document response"); }
    }

    boolean networkEnabled() { return networkEnabled; }

    synchronized void navigate(String url) throws IOException { navigate(url, (NavigationToken)null); }
    synchronized void navigate(String url, NavigationToken token) throws IOException {
        if (!networkEnabled) throw new UnsupportedOperationException("Network browser not provisioned");
        if (!request("NAVIGATE", url, 35, token).isEmpty()) {
            terminate(); throw new IOException("Unexpected navigation response");
        }
    }

    synchronized void navigate(String url,String headers) throws IOException { navigate(url, headers, null); }
    synchronized void navigate(String url,String headers,NavigationToken token) throws IOException {
        if(!networkEnabled)throw new UnsupportedOperationException("Network browser not provisioned");
        if(!request("NAVHEADERS",url+"\n"+headers,35,token).isEmpty())
            throw new IOException("Unexpected navigation response");
    }
    synchronized ProcessHandle browserProcess() throws IOException {
        String pid=request("BROWSERPID","",5);
        try{return ProcessHandle.of(Long.parseLong(pid)).filter(ProcessHandle::isAlive)
            .orElseThrow(()->new IOException("Native browser process unavailable"));}
        catch(NumberFormatException e){throw new IOException("Invalid browser process identity",e);}
    }
    synchronized String historyJson() throws IOException {
        StringBuilder snapshot=new StringBuilder();
        String chunk=request("HISTORYJSON","",15);
        while(!chunk.isEmpty()){
            snapshot.append(chunk);
            chunk=request("HISTORYNEXT","",5);
        }
        return snapshot.toString();
    }
    synchronized void clearHistory() throws IOException {
        if(!request("CLEARHISTORY","",15).equals("{}"))throw new IOException("Invalid history clear response");
    }
    synchronized void goToHistory(int id,String kind,String base,String html,NavigationToken token) throws IOException {
        String value=id+"\n"+kind+"\n"+(base==null?"":base+"\n"+html);
        if(!request("HISTORYGO",value,35,token).equals("1"))throw new IOException("Invalid indexed history response");
    }
    synchronized void reloadInline(String base,String html,NavigationToken token) throws IOException {
        if(!request("RELOADINLINE",base+"\n"+html,35,token).isEmpty())throw new IOException("Invalid inline reload response");
    }
    synchronized boolean[] history() throws IOException {
        String flags=request("HISTORY","",5);
        if(!flags.matches("[01]{2}"))throw new IOException("Invalid history flags");
        return new boolean[]{flags.charAt(0)=='1',flags.charAt(1)=='1'};
    }
    synchronized boolean traverse(boolean back) throws IOException { return traverse(back, null); }
    synchronized boolean traverse(boolean back, NavigationToken token) throws IOException {
        String value=request(back?"BACK":"FORWARD","",35,token);
        if(!value.equals("0")&&!value.equals("1"))throw new IOException("Invalid history response");
        return value.equals("1");
    }
    synchronized void post(String url,byte[] body) throws IOException { post(url, body, null); }
    synchronized void post(String url,byte[] body,NavigationToken token) throws IOException {
        if(!networkEnabled)throw new UnsupportedOperationException("Network browser not provisioned");
        if(!request("POST",url+"\n"+HEX.formatHex(body),35,token).isEmpty())
            throw new IOException("Unexpected POST response");
    }
    synchronized void reloadNetwork() throws IOException { reloadNetwork(null); }
    synchronized void reloadNetwork(NavigationToken token) throws IOException {
        if(!request("RELOAD","",35,token).isEmpty())throw new IOException("Unexpected reload response");
    }
    synchronized void loadHtmlWithBase(String base, String html) throws IOException { loadHtmlWithBase(base, html, null); }
    synchronized String frameTree() throws IOException {return request("FRAMETREE","",15);}
    synchronized String isolatedWorld(String frameId)throws IOException{return request("ISOLATEDWORLD",frameId,15);}
    synchronized void pushHtmlWithBase(int contextId,String base,String html,NavigationToken token)throws IOException{
        if(!request("PUSHBASE",contextId+"\n"+base+"\n"+html,35,token).isEmpty())
            throw new IOException("Invalid inline history push response");
    }
    synchronized void loadHtmlWithBase(String base, String html, NavigationToken token) throws IOException {
        if (!networkEnabled) throw new UnsupportedOperationException("Network browser not provisioned");
        if (base.indexOf('\n') >= 0 || !request("LOADBASE", base + "\n" + html, 35, token).isEmpty()) {
            terminate(); throw new IOException("Unexpected inline document response");
        }
    }


    public record NativeCookie(String name,String value,String domain,String path,long expiresAt,
                               boolean secure,boolean httpOnly,boolean persistent,int sameSite) {}
    synchronized String cookieJson(String url)throws IOException{
        StringBuilder snapshot=new StringBuilder();
        String chunk=request("COOKIEJSON",url,15);
        while(!chunk.isEmpty()){
            snapshot.append(chunk);chunk=request("HISTORYNEXT","",5);
        }
        return snapshot.toString();
    }
    synchronized java.util.List<NativeCookie> getNativeCookies(String url) throws IOException {
        String value=request("COOKIEGET",url,15);
        var result=new java.util.ArrayList<NativeCookie>();
        if(value.isEmpty())return result;
        for(String row:value.split("\n")){
            String[] f=row.split("\t",-1);
            if(f.length!=9)throw new IOException("Invalid native cookie frame");
            try{result.add(new NativeCookie(f[0],f[1],f[2],f[3],Long.parseLong(f[4]),
                f[5].equals("1"),f[6].equals("1"),f[7].equals("1"),Integer.parseInt(f[8])));}
            catch(NumberFormatException e){throw new IOException("Invalid native cookie metadata",e);}
        }
        return result;
    }
    synchronized void setNativeCookie(NativeCookie cookie,boolean delete) throws IOException {
        for(String field:java.util.List.of(cookie.name(),cookie.value(),cookie.domain(),cookie.path()))
            if(field.indexOf('\t')>=0||field.indexOf('\r')>=0||field.indexOf('\n')>=0)
                throw new IllegalArgumentException("Invalid native cookie field");
        String value=String.join("\t",cookie.name(),cookie.value(),cookie.domain(),cookie.path(),
            Long.toString(cookie.expiresAt()),cookie.secure()?"1":"0",cookie.httpOnly()?"1":"0",
            cookie.persistent()?"1":"0",Integer.toString(cookie.sameSite()));
        if(!request(delete?"COOKIEDELETE":"COOKIESET",value,15).isEmpty())throw new IOException("Invalid cookie update response");
    }
    synchronized boolean clearNativeCookies(boolean sessionOnly) throws IOException {
        String value=request("COOKIECLEAR",sessionOnly?"session":"all",15);
        if(!value.equals("0")&&!value.equals("1"))throw new IOException("Invalid cookie removal response");
        return value.equals("1");
    }
    synchronized boolean hasNativeCookies() throws IOException {
        String value=request("COOKIEHAS","",15);
        if(!value.equals("0")&&!value.equals("1"))throw new IOException("Invalid cookie query response");
        return value.equals("1");
    }
    boolean isOpen(){return !closed&&process.isAlive();}

    synchronized String setUserAgent(String value) throws IOException {
        return request("USERAGENT", value == null ? "" : value, 5);
    }

    synchronized void setCacheDisabled(boolean disabled)throws IOException {
        if(!request("CACHEMODE",disabled?"1":"0",20).isEmpty())throw new IOException("Invalid native cache policy response");
    }
    synchronized void clearBrowserCache()throws IOException {
        if(!request("CLEARCACHE","",20).isEmpty())throw new IOException("Invalid native cache clear response");
    }
    synchronized String userAgent() throws IOException {
        return request("GETUSERAGENT", "", 5);
    }

    synchronized String source() throws IOException { return request("SOURCE", "", 5); }

    /** Returns the browser's JSON result exactly once, without re-encoding it. */
    public synchronized String evaluate(String script) throws IOException {
        return request("EVAL", script, 20);
    }

    /** Applies and verifies the browser script setting before a document load. */
    public synchronized void setScriptEnabled(boolean enabled) throws IOException {
        if (!request("SCRIPT", enabled ? "1" : "0", 5).isEmpty()) {
            terminate(); throw new IOException("Unexpected settings response");
        }
    }

    /** Reads the native document title without running JavaScript. */
    public synchronized String title() throws IOException {
        return request("TITLE", "", 5);
    }

    synchronized void configureBridge(String script, java.util.function.Function<String,String> handler) throws IOException {
        if (!networkEnabled) throw new UnsupportedOperationException("JavaScript interface not provisioned");
        bridgeHandler = handler;
        try {
            if (!request("BRIDGE", script, 15).isEmpty()) throw new IOException("Invalid bridge configuration response");
        } catch (IOException | RuntimeException failure) {
            bridgeHandler = null; terminate(); throw failure;
        }
    }

    synchronized void setChromeEventsEnabled(boolean enabled) throws IOException {
        request("CHROME", enabled ? "1" : "0", 5);
    }

    synchronized void configureInterception(java.util.function.Function<String,InterceptedResponse> callback) throws IOException {
        interceptor=callback;requestInterceptor=null;
        if(!request("INTERCEPT",callback==null?"0":"1",5).isEmpty())throw new IOException("Invalid interception configuration");
    }
    synchronized void configureRequestInterception(java.util.function.Function<NativeResourceRequest,InterceptedResponse> callback)throws IOException{
        requestInterceptor=callback;interceptor=null;
        if(!request("INTERCEPT",callback==null?"0":"2",5).isEmpty())throw new IOException("Invalid interception configuration");
    }
    private static void appendHeader(StringBuilder headers,String name,String value){
        if(name==null||value==null||!name.matches("[!#$%&'*+.^_\u0060|~0-9A-Za-z-]+")||
                value.chars().anyMatch(ch->ch<32&&ch!=9||ch==127))
            throw new IllegalArgumentException("Invalid intercepted response header");
        headers.append(name).append(": ").append(value).append("\r\n");
    }
    private final class ResourceTask implements Runnable {
        private final String tag,url;
        private final NativeResourceRequest requestMetadata;
        private final Path body;
        private final java.util.concurrent.atomic.AtomicReference<InputStream> stream=new java.util.concurrent.atomic.AtomicReference<>();
        private volatile boolean cancelled;
        private volatile Thread runner;
        ResourceTask(String tag,String url,NativeResourceRequest metadata){this.tag=tag;this.url=url;requestMetadata=metadata;body=work.resolve("resource-"+tag+".body");}
        private boolean inactive(){return cancelled||closed||Thread.currentThread().isInterrupted();}
        private void closeStream(){
            InputStream source=stream.getAndSet(null);
            if(source!=null)try{source.close();}catch(IOException|RuntimeException ignored){}
        }
        void cancel(){
            synchronized(this){
                cancelled=true;
                if(runner!=null)runner.interrupt();
            }
            // Plugin streams may block in read/close. Never block the IPC
            // receiver or the browser teardown on arbitrary plugin code.
            if(stream.get()!=null){
                Thread closer=new Thread(this::closeStream,"orbit-resource-cancel");
                closer.setDaemon(true);closer.start();
            }
        }
        @Override public void run(){
            synchronized(this){runner=Thread.currentThread();}
            RESOURCE_THREAD.set(true);
            boolean published=false;
            try {
                if(inactive())return;
                String metadata="FAIL";
                try {
                    var callback=interceptor;
                    var modern=requestInterceptor;
                    var override=navigationOverride;
                    boolean handled=requestMetadata!=null&&requestMetadata.overrideEligible()&&override!=null&&override.test(requestMetadata);
                    var response=handled?null:requestMetadata!=null?(modern==null?null:modern.apply(requestMetadata)):
                            (callback==null?null:callback.apply(url));
                    if(handled)metadata="OVERRIDE";
                    else if(response==null)metadata="PASS";
                    else {
                        InputStream source=response.data();
                        stream.set(source);
                        if(inactive())return;
                        StringBuilder headers=new StringBuilder();
                        var supplied=response.responseHeaders();
                        boolean hasContentType=false;
                        if(supplied!=null)for(var field:supplied.entrySet()){
                            appendHeader(headers,field.getKey(),field.getValue());
                            if(field.getKey().equalsIgnoreCase("Content-Type"))hasContentType=true;
                        }
                        if(!hasContentType&&response.mimeType()!=null){
                            String type=response.mimeType();
                            if(response.encoding()!=null)type+="; charset="+response.encoding();
                            appendHeader(headers,"Content-Type",type);
                        }
                        metadata=response.statusCode()+"\n"+response.reasonPhrase()+"\n"+headers;
                        if(metadata.getBytes(StandardCharsets.UTF_8).length>MAX_BYTES)throw new IOException("Response metadata exceeds transport");
                        if(inactive())return;
                        try(var dest=Files.newOutputStream(body,StandardOpenOption.CREATE_NEW)){
                            if(source!=null){
                                byte[] buffer=new byte[65536];
                                while(!inactive()){
                                    int count=source.read(buffer);
                                    if(count<0)break;
                                    if(count>0&&!inactive())dest.write(buffer,0,count);
                                }
                            }
                        }
                    }
                }catch(Exception failure){metadata="FAIL";}
                finally{closeStream();}
                if(inactive())return;
                if(metadata.equals("FAIL"))Files.deleteIfExists(body);
                sendLine("RESOURCE_RETURN "+tag+" "+HEX.formatHex(metadata.getBytes(StandardCharsets.UTF_8)));
                published=!metadata.equals("FAIL")&&!metadata.equals("PASS")&&!metadata.equals("OVERRIDE");
            }catch(IOException ignored){/* The peer may have closed. */}
            finally{
                RESOURCE_THREAD.remove();
                synchronized(this){runner=null;}
                resourceTasks.remove(tag,this);
                if(!published)try{Files.deleteIfExists(body);}catch(IOException ignored){}
            }
        }
    }
    private void sendLine(String line) throws IOException {
        synchronized (writeLock) {
            output.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
            output.flush();
        }
    }

    private void receiveLoop() {
        try {
            while (!closed) {
                String line = readLine();
                if(line.startsWith("RESOURCE ")||line.startsWith("REQUEST ")){
                    String[] frame=line.split(" ",3);
                    if(frame.length!=3||!frame[1].matches("[0-9]{1,20}"))throw new IOException("Invalid resource request frame");
                    String url=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(HEX.parseHex(frame[2]))).toString();
                    NativeResourceRequest metadata=frame[0].equals("REQUEST")?NativeResourceRequest.parse(url):null;
                    ResourceTask task=new ResourceTask(frame[1],metadata==null?url:metadata.getUrl().toString(),metadata);
                    if(resourceTasks.putIfAbsent(frame[1],task)!=null)throw new IOException("Duplicate resource request");
                    try{interceptionExecutor.execute(task);}
                    catch(RejectedExecutionException full){
                        resourceTasks.remove(frame[1],task);
                        sendLine("RESOURCE_RETURN "+frame[1]+" "+HEX.formatHex("FAIL".getBytes(StandardCharsets.UTF_8)));
                    }
                    continue;
                }
                if(line.startsWith("RESOURCE_CANCEL ")){
                    String tag=line.substring("RESOURCE_CANCEL ".length());
                    if(!tag.matches("[0-9]{1,20}"))throw new IOException("Invalid resource cancellation");
                    ResourceTask task=resourceTasks.get(tag);
                    if(task!=null)task.cancel();
                    continue;
                }
                if(line.startsWith("EVENT ")){
                    String[] event=line.split(" ",4);
                    if(event.length!=4||!java.util.Set.of("START","FINISH","ERROR","LOADERROR","TITLE","CANCELLED","SOURCE","OVERRIDDEN").contains(event[1]))
                        throw new IOException("Invalid navigation event");
                    var handler=navigationHandler;
                    if(handler!=null)handler.accept(new NavigationEvent(event[1],
                        StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(HEX.parseHex(event[2]))).toString(),
                        StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(HEX.parseHex(event[3]))).toString()));
                    continue;
                }
                if (!line.startsWith("CALL ")) { replies.add(line); continue; }
                String[] frame = line.split(" ", 3);
                if (frame.length != 3 || !frame[1].matches("[0-9]{1,20}"))
                    throw new IOException("Invalid JavaScript interface frame");
                String value = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(HEX.parseHex(frame[2]))).toString();
                var handler = bridgeHandler;
                bridgeExecutor.execute(() -> {
                    BRIDGE_THREAD.set(true);
                    String result = "{\"ok\":false}";
                    try {
                        if (handler != null) result = handler.apply(value);
                    } catch (Throwable ignored) { /* return a generic script error */ }
                    finally { BRIDGE_THREAD.remove(); }
                    byte[] bytes = result.getBytes(StandardCharsets.UTF_8);
                    if (bytes.length > MAX_BYTES) bytes = "{\"ok\":false}".getBytes(StandardCharsets.UTF_8);
                    try { sendLine("RETURN " + frame[1] + " " + HEX.formatHex(bytes)); }
                    catch (IOException ignored) { /* host will detect broken pipe */ }
                });
            }
        } catch (Exception failure) {
            replies.add("EOF");
        }
    }

    private String request(String command, String value, int seconds) throws IOException {
        return request(command, value, seconds, null);
    }
    private String request(String command, String value, int seconds, NavigationToken token) throws IOException {
        if (closed) throw new IOException("Browser session closed");
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Browser request exceeds the supported payload contract");
        }
        String line;
        try {
            line = await(() -> {
                synchronized (writeLock) {
                    if (token != null) {
                        if (token.cancelled) return "ERR NAVIGATION_CANCELLED";
                        token.tag = Long.toString(++navigationSequence);
                        sendLine("NAVREQ " + token.tag + " " + command + " " + HEX.formatHex(bytes));
                    } else {
                        sendLine(command + " " + HEX.formatHex(bytes));
                    }
                }
                return replies.take();
            }, seconds);
        } finally {
            if (token != null) synchronized (writeLock) { token.tag = null; }
        }
        if (line.equals("ERR NAVIGATION_CANCELLED")) throw new NavigationCancelledException();
        if (token != null) token.check();
        if (line.startsWith("ERR ") && line.substring(4).matches("[A-Z_]{1,64}")) {
            throw new IOException("Browser request rejected: " + line.substring(4));
        }
        if (!line.startsWith("OK ")) { terminate(); throw new IOException("Invalid browser response"); }
        try {
            byte[] decoded = HEX.parseHex(line.substring(3));
            return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(decoded)).toString();
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException failure) {
            terminate();
            throw new IOException("Invalid browser response payload", failure);
        }
    }

    private String readLine() throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        while (true) {
            int c = input.read();
            if (c == -1) throw new EOFException("Browser process exited");
            if (c == '\n') break;
            if (c == '\r') continue;
            if (c < 32 || c > 126 || buffer.size() >= MAX_LINE) throw new IOException("Invalid browser frame");
            buffer.write(c);
        }
        return buffer.toString(StandardCharsets.US_ASCII);
    }

    private <T> T await(Callable<T> operation, int seconds) throws IOException {
        Future<T> future = io.submit(operation);
        try {
            return future.get(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            future.cancel(true);
            terminate();
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Browser operation interrupted");
        } catch (TimeoutException | ExecutionException failure) {
            future.cancel(true);
            terminate();
            throw new IOException("Browser process failed or exceeded its deadline", failure);
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        try {
            await(() -> {
                sendLine("CLOSE");
                return replies.take();
            }, 5);
            process.waitFor(15, TimeUnit.SECONDS);
        } catch (IOException ignored) {
            // terminate() owns cleanup on both normal and failed shutdown.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            terminate();
        }
    }

    private void terminate() {
        if (closed) return;
        closed = true;
        // Stop the host before closing streams so a blocked reader cannot hang cleanup.
        if (process.isAlive()) {
            if(!sharedProfile)process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
        try { process.waitFor(5, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        bridgeHandler = null;
        navigationHandler = null;
        interceptor=null;
        resourceTasks.values().forEach(ResourceTask::cancel);
        interceptionExecutor.shutdownNow();
        bridgeExecutor.shutdownNow();
        io.shutdownNow();
        try { output.close(); } catch (IOException ignored) {}
        try { input.close(); } catch (IOException ignored) {}
        cleanup(work);
    }

    private static void cleanup(Path directory) {
        for (int attempt = 0; attempt < 15 && Files.exists(directory); attempt++) {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    try { Files.deleteIfExists(path); } catch (IOException ignored) {}
                }
            } catch (IOException ignored) {}
            if (!Files.exists(directory)) return;
            try { Thread.sleep(200); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
        }
    }
}

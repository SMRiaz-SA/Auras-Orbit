package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class JavaScriptBridgeProof {
    public static class Base {
        @JavascriptInterface public String inherited(String text) { return "base:" + text; }
    }
    public static final class Handle {
        private final String value;
        Handle(String value){this.value=value;}
        @JavascriptInterface public String read(){return value;}
        public String unannotated(){throw new AssertionError("Unannotated transient method exposed");}
    }
    public static final class Receiver extends Base {
        final Handle shared=new Handle("shared");
        @JavascriptInterface public Handle shared(){return shared;}
        @JavascriptInterface public Handle create(String text){return new Handle(text);}
        @JavascriptInterface public String consume(Handle handle){return handle.read();}
        @JavascriptInterface public Receiver self(){return this;}
        @JavascriptInterface public String overload(int value){return "int:"+value;}
        @JavascriptInterface public String overload(String value){return "string:"+value;}
        final AtomicInteger calls = new AtomicInteger();
        final BlockingQueue<String> idle = new LinkedBlockingQueue<>();
        @JavascriptInterface public int sum(int a, int b) {
            if (!Thread.currentThread().getName().equals("orbit-javascript-interface"))
                throw new AssertionError("Wrong bridge thread");
            calls.incrementAndGet(); return a+b;
        }
        @JavascriptInterface public String[] array(String[] value) { return value; }
        @JavascriptInterface public String nullable(String value) { return value; }
        @JavascriptInterface public int[] ints(int[] value) { return value; }
        @JavascriptInterface public double number(double value) { return value; }
        @JavascriptInterface public int integer(int value) { return value; }
        @JavascriptInterface public char character(char value) { return value; }
        @JavascriptInterface public void signal(String text) { idle.add(text); }
        @JavascriptInterface public String fail() { throw new IllegalStateException("fixture"); }
        public String unannotated() { throw new AssertionError("Private method exposed"); }
    }
    static void equal(Object a,Object b) {
        if(!Objects.equals(a,b))throw new AssertionError("Expected "+a+", got "+b);
    }
    static String next(BlockingQueue<String> events) throws Exception {
        String value=events.poll(45,TimeUnit.SECONDS);
        if(value==null)throw new AssertionError("Bridge callback deadline");
        return value;
    }
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("orbit-bridge-proof-");
        Path work=Files.createDirectory(root.resolve("browser"));
        ExecutorService callbacks=Executors.newSingleThreadExecutor();
        BlockingQueue<String> events=new LinkedBlockingQueue<>();
        Path binaries=Path.of(args[0]);
        try(var scope=new InlineWebViewWorkerScope(()->new InlineBrowserSession(binaries,work,true),
                root.resolve("context"),callbacks,(op,err)->events.add("ERROR:"+op+":"+err.getMessage()))) {
            WebView view=new WebView(scope.context());
            Receiver receiver=new Receiver();
            view.setWebViewClient(new WebViewClient(){
                @Override public void onPageFinished(WebView v,String url){events.add("loaded");}
            });
            view.getSettings().setJavaScriptEnabled(true);
            view.addJavascriptInterface(receiver,"AndroidFixture");
            view.loadDataWithBaseURL(null,"<title>Bridge</title><script>try{window.answer=AndroidFixture.sum(19,23);setTimeout(()=>AndroidFixture.signal('idle'),700)}catch(e){window.bridgeError=String(e)}</script>",null,null,null);
            equal("loaded",next(events));
            // Native call occurs from page script while load RPC is in progress.
            view.evaluateJavascript("[typeof AndroidFixture, typeof chrome, window.bridgeError, window.answer]",events::add);
            System.out.println("BRIDGE_DIAGNOSTIC="+next(events));
            view.evaluateJavascript("window.answer",events::add);
            equal("42",next(events));
            // Native call occurs on idle pipe; no evaluation or load request pending.
            equal("idle",next(receiver.idle));
            view.evaluateJavascript("[AndroidFixture.inherited('x'),AndroidFixture.array(['a','b']),AndroidFixture.nullable(null),typeof AndroidFixture.unannotated,typeof AndroidFixture.getClass]",events::add);
            equal("[\"base:x\",[\"a\",\"b\"],null,\"undefined\",\"undefined\"]",next(events));
            view.evaluateJavascript("(()=>{try{AndroidFixture.fail();return 'bad'}catch(e){return 'caught'}})()",events::add);
            equal("\"caught\"",next(events));
            view.evaluateJavascript("[AndroidFixture.ints(new Int16Array([2,-3,42])),AndroidFixture.ints({0:6,2:8,length:3}),AndroidFixture.nullable(undefined),typeof AndroidFixture.signal('void'),Number.isNaN(AndroidFixture.number(NaN)),AndroidFixture.number(Infinity)===Infinity,AndroidFixture.integer(3.9),AndroidFixture.character(65)]",events::add);
            equal("[[2,-3,42],[6,0,8],\"undefined\",\"undefined\",true,true,3,65]",next(events));
            equal("void",next(receiver.idle));
            System.out.println("ADVANCED_BRIDGE_VALUE_PROOF_PASSED");
            view.evaluateJavascript("(()=>{const a=AndroidFixture.shared(),b=AndroidFixture.shared(),c=AndroidFixture.create('new');return [a===b,a!==c,a.read(),AndroidFixture.consume(c),AndroidFixture.self()===AndroidFixture,typeof c.unannotated,typeof c.getClass]})()",events::add);
            equal("[true,true,\"shared\",\"new\",true,\"undefined\",\"undefined\"]",next(events));
            view.evaluateJavascript("(()=>{try{AndroidFixture.consume({read:()=>\"fake\"});return false}catch(e){return true}})()",events::add);
            equal("true",next(events));
            var chosen=Arrays.stream(Receiver.class.getMethods()).filter(m->m.getName().equals("overload")&&m.getParameterCount()==1).findFirst().orElseThrow();
            boolean integerOverload=chosen.getParameterTypes()[0]==int.class;
            view.evaluateJavascript("[AndroidFixture.overload(7),AndroidFixture.overload('word')]",events::add);
            equal(integerOverload?"[\"int:7\",\"int:0\"]":"[\"string:7\",\"string:word\"]",next(events));
            System.out.println("BRIDGE_ARITY_OVERLOAD_PASSED");
            System.out.println("BRIDGE_OBJECT_REFERENCE_PASSED");
            equal(1,receiver.calls.get());
            view.removeJavascriptInterface("AndroidFixture");
            view.evaluateJavascript("AndroidFixture.sum(1,2)",events::add);
            equal("3",next(events)); // Removal applies on next explicit load.
            view.loadDataWithBaseURL(null,"<title>Removed</title>",null,null,null);
            equal("loaded",next(events));
            view.evaluateJavascript("typeof AndroidFixture",events::add);
            equal("\"undefined\"",next(events));
            equal(2,receiver.calls.get());
            System.out.println("JAVASCRIPT_BRIDGE_PROOF_PASSED");
        } finally {
            callbacks.shutdownNow();
            try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
        }
    }
}

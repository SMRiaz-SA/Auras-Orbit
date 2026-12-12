package com.lagradost.cloudstream3.desktop.pluginbrowser;

import java.nio.file.*;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import com.sun.net.httpserver.HttpServer;

/** The plugin host must not inherit the player WebView's unsafe launch environment. */
public final class PluginBrowserEnvironmentProof {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[0].equals("child")) {
            child(Path.of(args[1]), Path.of(args[2]));
            return;
        }
        verify(Path.of(args[0]));
    }
    static void verify(Path binaries) throws Exception {
        Path root=Files.createTempDirectory("orbit-browser-env-proof-");
        Path work=Files.createDirectory(root.resolve("work"));
        Path poison=root.resolve("foreign-profile");
        Path invalid=root.resolve("missing-runtime");
        String java=Path.of(System.getProperty("java.home"),"bin","java.exe").toString();
        String cp=Path.of(InlineBrowserSession.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + File.pathSeparator + Path.of(PluginBrowserEnvironmentProof.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var launch=new ProcessBuilder(java,"-cp",cp,PluginBrowserEnvironmentProof.class.getName(),
                "child",binaries.toAbsolutePath().toString(),work.toString());
        launch.environment().put("WEBVIEW2_USER_DATA_FOLDER",poison.toString());
        launch.environment().put("WEBVIEW2_BROWSER_EXECUTABLE_FOLDER",invalid.toString());
        launch.environment().put("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS","--disable-web-security");
        launch.redirectErrorStream(true);
        launch.redirectOutput(root.resolve("child.log").toFile());
        Process process=launch.start();
        try {
            check(process.waitFor(100,TimeUnit.SECONDS),"Poisoned environment child timeout");
            String log=Files.readString(root.resolve("child.log"));
            check(process.exitValue()==0,"Child failed: "+log);
            check(log.contains("BROWSER_ENVIRONMENT_CHILD_PASSED"),"Missing child proof");
            check(!Files.exists(poison),"Browser used unassigned profile");
            try(var files=Files.list(work)){check(files.findAny().isEmpty(),"Browser work leaked");}
            System.out.println("PLUGIN_BROWSER_ENVIRONMENT_ISOLATION_PASSED");
        } finally {
            if(process.isAlive()){process.destroyForcibly();process.waitFor(5,TimeUnit.SECONDS);}
            try(var paths=Files.walk(root)){
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
    private static void child(Path binaries,Path work)throws Exception{
        HttpServer foreign=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var foreignRequests=new java.util.concurrent.atomic.AtomicInteger();
        foreign.createContext("/",e->{
            foreignRequests.incrementAndGet();
            byte[] data="<title>Foreign</title><body>foreign</body>".getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type","text/html; charset=utf-8");
            e.sendResponseHeaders(200,data.length);
            try(var out=e.getResponseBody()){out.write(data);}
        });
        foreign.start();
        try(var browser=new InlineBrowserSession(binaries,work,true)){
            HttpServer main=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            main.createContext("/",e->{
                byte[] data=("<title>Parent</title><iframe id='frame' src='http://127.0.0.1:"+
                        foreign.getAddress().getPort()+"/'></iframe>").getBytes(StandardCharsets.UTF_8);
                e.getResponseHeaders().set("Content-Type","text/html; charset=utf-8");
                e.sendResponseHeaders(200,data.length);
                try(var out=e.getResponseBody()){out.write(data);}
            });
            main.start();
            try {
                browser.navigate("http://127.0.0.1:"+main.getAddress().getPort()+"/");
                check(browser.title().equals("Parent"),"Main document not loaded");
                check(foreignRequests.get()>0,"Cross-origin frame was not requested");
                check(browser.evaluate("document.getElementById('frame').contentDocument===null").equals("true"),
                        "Cross-origin frame was readable");
                System.out.println("BROWSER_ENVIRONMENT_CHILD_PASSED");
            } finally {main.stop(0);}
        } finally {foreign.stop(0);}
    }
}

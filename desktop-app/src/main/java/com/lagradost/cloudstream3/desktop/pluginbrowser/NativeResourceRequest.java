package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.net.Uri;
import android.webkit.WebResourceRequest;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** Snapshot of the request available at the WebView2 interception boundary. */
record NativeResourceRequest(Uri url,String method,boolean mainFrame,boolean redirect,
                             boolean gesture,boolean overrideEligible,Map<String,String> headers) implements WebResourceRequest {
    static NativeResourceRequest parse(String frame)throws IOException{
        String[] fields=frame.split("\n",-1);
        if(fields.length<4||!fields[1].matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")||
                !fields[2].matches("[01]{4}")||!fields[fields.length-1].isEmpty())
            throw new IOException("Invalid native request metadata");
        Map<String,String> headers=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for(int i=3;i<fields.length-1;i++){
            String row=fields[i];int tab=row.indexOf('\t');
            if(tab<=0)throw new IOException("Invalid request header frame");
            String name=row.substring(0,tab),value=row.substring(tab+1);
            if(!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")||
                    value.chars().anyMatch(ch->ch<32&&ch!=9||ch==127))
                throw new IOException("Invalid request header metadata");
            headers.merge(name,value,(a,b)->a+", "+b);
        }
        return new NativeResourceRequest(Uri.parse(fields[0]),fields[1],fields[2].charAt(0)=='1',
                fields[2].charAt(1)=='1',fields[2].charAt(2)=='1',fields[2].charAt(3)=='1',Collections.unmodifiableMap(headers));
    }
    @Override public Uri getUrl(){return url;}
    @Override public String getMethod(){return method;}
    @Override public boolean isForMainFrame(){return mainFrame;}
    @Override public boolean isRedirect(){return redirect;}
    @Override public boolean hasGesture(){return gesture;}
    @Override public Map<String,String> getRequestHeaders(){return headers;}
}

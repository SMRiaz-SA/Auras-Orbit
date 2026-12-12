package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.graphics.Bitmap;
import android.webkit.WebHistoryItem;
import android.webkit.WebBackForwardList;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.*;

/** Immutable snapshots of Chromium's actual navigation entries. */
final class NativeHistory {
    private static final ObjectMapper JSON=new ObjectMapper();
    record InlineEntry(String base,String html,String logicalUrl) {}
    record Entry(int id,String nativeUrl,String originalUrl,String title,InlineEntry inline) {
        String url(){return inline!=null?inline.logicalUrl():nativeUrl.startsWith("data:")?"about:blank":nativeUrl;}
        String original(){return inline!=null?inline.logicalUrl():originalUrl.isEmpty()?url():originalUrl;}
        String kind(){return inline!=null&&inline.base()!=null?"base":nativeUrl.startsWith("data:")||nativeUrl.equals("about:blank")?"opaque":"network";}
    }
    record Snapshot(List<Entry> entries,int index) {
        Entry current(){return at(index);}
        Entry at(int position){return position>=0&&position<entries.size()?entries.get(position):null;}
        Entry offset(int steps){long p=(long)index+steps;return p>=0&&p<entries.size()?entries.get((int)p):null;}
        WebBackForwardList androidList(){return new ListSnapshot(entries,index);}
    }
    static Snapshot parse(String json,Map<Integer,InlineEntry> known)throws IOException{
        JsonNode root=JSON.readTree(json);
        if(root==null||!root.path("currentIndex").isIntegralNumber()||!root.path("entries").isArray())
            throw new IOException("Invalid native history snapshot");
        int index=root.path("currentIndex").intValue();
        List<Entry> entries=new ArrayList<>();
        Set<Integer> ids=new HashSet<>();
        for(JsonNode n:root.path("entries")){
            if(!n.path("id").isIntegralNumber()||!n.path("id").canConvertToInt()||
                    !n.path("url").isTextual()||!n.path("userTypedURL").isTextual()||!n.path("title").isTextual())
                throw new IOException("Invalid native history entry");
            int id=n.path("id").intValue();
            if(id<=0||!ids.add(id))throw new IOException("Duplicate or invalid native history identity");
            String url=n.path("url").textValue();
            entries.add(new Entry(id,url,n.path("userTypedURL").textValue(),n.path("title").textValue(),known.get(id)));
        }
        if(entries.size()==1&&entries.get(0).nativeUrl().isEmpty()&&index==0)return new Snapshot(List.of(),-1);
        if(entries.isEmpty()&&index==-1)return new Snapshot(List.of(),-1);
        if(index<0||index>=entries.size())throw new IOException("Invalid native history index");
        return new Snapshot(List.copyOf(entries),index);
    }
    private static final class Item extends WebHistoryItem {
        private final int id;
        private final String url,original,title;
        Item(Entry e){id=e.id();url=e.url();original=e.original();title=e.title();}
        @Override public int getId(){return id;}
        @Override public String getUrl(){return url;}
        @Override public String getOriginalUrl(){return original;}
        @Override public String getTitle(){return title;}
        @Override public Bitmap getFavicon(){return null;} // Native favicon retrieval is a separate contract.
        @Override protected WebHistoryItem clone(){return this;}
    }
    private static final class ListSnapshot extends WebBackForwardList {
        private final List<WebHistoryItem> items;
        private final int index;
        ListSnapshot(List<Entry> entries,int index){items=entries.stream().map(e->(WebHistoryItem)new Item(e)).toList();this.index=index;}
        @Override public int getCurrentIndex(){return index;}
        @Override public WebHistoryItem getCurrentItem(){return getItemAtIndex(index);}
        @Override public WebHistoryItem getItemAtIndex(int i){return i>=0&&i<items.size()?items.get(i):null;}
        @Override public int getSize(){return items.size();}
        @Override protected WebBackForwardList clone(){return this;}
    }
}

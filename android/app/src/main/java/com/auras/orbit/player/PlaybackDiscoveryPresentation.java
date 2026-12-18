package com.auras.orbit.player;

import com.auras.orbit.providers.ProviderOutcome;
import com.auras.orbit.providers.ResolvedProviderTarget;
import com.auras.orbit.providers.UnifiedPlaybackDiscovery;
import java.util.*;

/** Read-only projection of the exact admitted sources and provider outcomes. No playback secrets. */
public final class PlaybackDiscoveryPresentation {
    public final List<Row> rows;
    public final int accepted, active, completed, unavailable;
    public static final class Row {
        public final String name, state, identity;
        public final int returned, accepted;
        public final boolean cached;
        Row(String name,String state,String identity,int returned,int accepted,boolean cached){
            this.name=name;this.state=state;this.identity=identity;this.returned=returned;this.accepted=accepted;this.cached=cached;
        }
        String line(){return name+" · "+state+" · "+accepted+(cached?" (cached)":"");}
    }
    private PlaybackDiscoveryPresentation(List<Row> rows,int accepted,int active,int completed,int unavailable){
        this.rows=Collections.unmodifiableList(rows);this.accepted=accepted;this.active=active;
        this.completed=completed;this.unavailable=unavailable;
    }
    public static PlaybackDiscoveryPresentation from(
            List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes,
            List<PlaybackRequest.Source> sources,boolean stopped){
        Map<ResolvedProviderTarget,Integer> counts=new IdentityHashMap<>();
        int accepted=0,active=0,completed=0,unavailable=0;
        for(PlaybackRequest.Source source:sources){
            if(source==null||source.playbackOwner==null||!source.playbackOwner.isCurrent())continue;
            ResolvedProviderTarget owner=source.playbackOwner;
            Integer count=counts.get(owner);
            counts.put(owner,count==null?1:count+1);
        }
        List<Row> rows=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> outcome:outcomes){
            if(outcome==null||!seen.add(outcome.provider.id))continue;
            boolean owned=outcome.value!=null&&outcome.status!=ProviderOutcome.Status.CANCELLED
                    &&outcome.value.target.isCurrent()
                    &&outcome.provider.id.equals(outcome.value.target.provider.descriptor().id);
            Integer matched=owned?counts.get(outcome.value.target):null;
            int count=matched==null?0:matched;
            accepted+=count;
            int returned=owned?outcome.value.result.links.size():0;
            String state;
            switch(outcome.status){
                case LOADING: state=stopped?"Stopped":owned?"Resolving":"Matching";if(stopped)unavailable++;else active++;break;
                case SUCCESS:
                    if(outcome.value!=null&&!owned){state="Unavailable";unavailable++;}
                    else {state=count>0?(!outcome.value.result.resolved?"Partial results":"Complete"):"No accepted links";completed++;}
                    break;
                case TIMEOUT: state="Timed out";unavailable++;break;
                case CANCELLED: state="Cancelled";unavailable++;break;
                default:
                    state=isMatchReason(outcome.message)?outcome.message:
                            "No streams".equals(outcome.message)?"No resolved streams":
                            "Network unavailable".equals(outcome.message)?"Offline":
                            "Connection timed out".equals(outcome.message)?"Connection timeout":
                            "Secure connection failed".equals(outcome.message)?"TLS failed":
                            "Network request failed".equals(outcome.message)?"Network failed":"Failed";
                    unavailable++;
            }
            String runtime=outcome.provider.id.startsWith("stremio-")?" (Stremio)":
                    outcome.provider.id.startsWith("cs3:")?" (CS3)":"";
            String identity=owned||"No streams".equals(outcome.message)?"matched":
                    isMatchReason(outcome.message)?"unverified":"unknown";
            rows.add(new Row(displayName(outcome.provider.name)+runtime,state,identity,returned,count,owned&&outcome.value.fromCache));
        }
        return new PlaybackDiscoveryPresentation(rows,accepted,active,completed,unavailable);
    }
    private static boolean isMatchReason(String message) {
        return "No verified match".equals(message) || "Search or details unavailable".equals(message)
                || "Incomplete search".equals(message) || "Search conversion incomplete".equals(message)
                || "Search limit reached".equals(message)
                || "Missing details reference".equals(message) || "Too many matching titles".equals(message)
                || "Details unavailable".equals(message) || "No matching title".equals(message)
                || "Identity could not be verified".equals(message)
                || "Title or type mismatch".equals(message) || "Missing release year".equals(message)
                || "Release year mismatch".equals(message) || "IMDb identity mismatch".equals(message)
                || "Insufficient identity evidence".equals(message) || "Ambiguous identity".equals(message)
                || "Episode or playback reference unavailable".equals(message);
    }
    public String summary(){
        return rows.size()+" providers · "+active+" scanning · "+completed+" complete"
                +(unavailable>0?" · "+unavailable+" unavailable":"");
    }
    public String compact(int max){
        max=Math.max(0,max);
        StringBuilder s=new StringBuilder(summary());
        for(int i=0;i<Math.min(max,rows.size());i++)s.append('\n').append(rows.get(i).line());
        if(rows.size()>max)s.append("\n+").append(rows.size()-max).append(" more providers");
        return s.toString();
    }
    public static String ownerName(PlaybackRequest.Source source){
        return source.playbackOwner==null?"":displayName(source.playbackOwner.provider.descriptor().name);
    }
    private static String displayName(String value){
        String name=value==null?"Provider":value.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        if(name.contains("://"))return "Provider";
        return name.length()>42?name.substring(0,39)+"…":name.isEmpty()?"Provider":name;
    }
}

package com.auras.orbit.providers;

import com.auras.orbit.player.PlaybackDiscoveryPresentation;
import com.auras.orbit.player.PlaybackRequest;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlaybackDiscoveryPresentationTest {
    private static MediaProvider provider(String id,String name){
        return new MediaProvider(){
            @Override public ProviderDescriptor descriptor(){return new ProviderDescriptor(id,name,false,true,true,true,false);}
            @Override public String profileScopeId(){return "fixture";}
            @Override public boolean isRegistrationCurrent(){return true;}
        };
    }
    private static ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> outcome(MediaProvider p,
            ProviderOutcome.Status status,UnifiedPlaybackDiscovery.OwnedResult value,String message){
        return new ProviderOutcome<>(p.descriptor(),0,1,status,value,message);
    }
    private static UnifiedPlaybackDiscovery.OwnedResult result(MediaProvider p,boolean cache){
        ProviderLinkCandidate link=new ProviderLinkCandidate("link","Fixture","Internal",
                "https://example.invalid/video.mp4","",720,"VIDEO","",Collections.emptyMap());
        return new UnifiedPlaybackDiscovery.OwnedResult(new ResolvedProviderTarget(p,"fixture","secret-payload"),
                new ProviderLinkResult(true,Collections.singletonList(link),Collections.emptyList(),""),cache);
    }
    @Test public void countsAdmittedOwnerSourcesRatherThanExtractorNames(){
        MediaProvider a=provider("cs3:a","StreamPlay"), b=provider("stremio-b","Other");
        List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes=Arrays.asList(
                outcome(a,ProviderOutcome.Status.LOADING,result(a,false),""),
                outcome(b,ProviderOutcome.Status.SUCCESS,result(b,true),""));
        List<PlaybackRequest.Source> sources=PlaybackRequest.ownedSources(outcomes);
        PlaybackDiscoveryPresentation p=PlaybackDiscoveryPresentation.from(outcomes,sources,false);
        assertEquals(2,p.accepted);assertEquals(1,p.active);assertEquals(1,p.completed);
        assertEquals(1,p.rows.get(0).returned);assertEquals(1,p.rows.get(0).accepted);
        assertTrue(p.rows.get(1).cached);assertTrue(p.compact(6).contains("Other (Stremio)"));
        assertTrue(p.compact(6).contains("StreamPlay (CS3)"));
        assertEquals("Other",PlaybackDiscoveryPresentation.ownerName(sources.get(1)));
        assertFalse(p.compact(6).contains("secret-payload"));
    }
    @Test public void conversionLossIsShownAsUnverifiedRatherThanGenericFailure(){
        MediaProvider a=provider("cs3:a","A");
        PlaybackDiscoveryPresentation p=PlaybackDiscoveryPresentation.from(
                Collections.singletonList(outcome(a,ProviderOutcome.Status.FAILURE,null,
                        "Search conversion incomplete")),Collections.emptyList(),false);
        assertEquals("Search conversion incomplete",p.rows.get(0).state);
        assertEquals("unverified",p.rows.get(0).identity);
        assertEquals(1,p.unavailable);
    }
    @Test public void sourcesFromDifferentRegistrationCannotBeCreditedByIdAlone(){
        MediaProvider current=provider("cs3:a","A"), previous=provider("cs3:a","A");
        List<PlaybackRequest.Source> stale=PlaybackRequest.ownedSources(Collections.singletonList(
                outcome(previous,ProviderOutcome.Status.SUCCESS,result(previous,false),"")));
        PlaybackDiscoveryPresentation p=PlaybackDiscoveryPresentation.from(
                Collections.singletonList(outcome(current,ProviderOutcome.Status.SUCCESS,
                        result(current,false),"")),stale,false);
        assertEquals(0,p.accepted);
        assertEquals(0,p.rows.get(0).accepted);
        assertEquals("No accepted links",p.rows.get(0).state);
    }
    @Test public void zeroAcceptedIsNotCountedAsSuccessfulPlayback(){
        MediaProvider a=provider("cs3:a","A");
        List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes=Collections.singletonList(
                outcome(a,ProviderOutcome.Status.SUCCESS,result(a,false),""));
        PlaybackDiscoveryPresentation p=PlaybackDiscoveryPresentation.from(outcomes,Collections.emptyList(),false);
        assertEquals(0,p.accepted);assertEquals(1,p.rows.get(0).returned);
        assertEquals("No accepted links",p.rows.get(0).state);
    }
    @Test public void safeFailureCategoriesAndSkipFreeze(){
        MediaProvider a=provider("cs3:a","A"),b=provider("stremio-b","B"),c=provider("cs3:c","C"),d=provider("cs3:d","D");
        List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes=Arrays.asList(
                outcome(a,ProviderOutcome.Status.FAILURE,null,"No verified match"),
                outcome(b,ProviderOutcome.Status.FAILURE,null,"No streams"),
                outcome(c,ProviderOutcome.Status.TIMEOUT,null,"secret"),
                outcome(d,ProviderOutcome.Status.LOADING,null,""));
        PlaybackDiscoveryPresentation p=PlaybackDiscoveryPresentation.from(outcomes,Collections.emptyList(),true);
        assertEquals(0,p.active);assertEquals(4,p.unavailable);
        assertEquals("No verified match",p.rows.get(0).state);
        assertEquals("No resolved streams",p.rows.get(1).state);
        assertEquals("Timed out",p.rows.get(2).state);
        assertEquals("Stopped",p.rows.get(3).state);
        assertFalse(p.compact(6).contains("secret"));
        assertTrue(p.compact(2).contains("+2 more providers"));
    }
    @Test public void projectionReusesUnchangedOwnerAndDropsCancelledResults(){
        MediaProvider a=provider("cs3:a","A"), b=provider("stremio-b","B");
        UnifiedPlaybackDiscovery.OwnedResult ar=result(a,false),br=result(b,false);
        ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> ao=outcome(a,ProviderOutcome.Status.SUCCESS,ar,"");
        PlaybackRequest.OwnedSourceProjection projection=new PlaybackRequest.OwnedSourceProjection();
        List<PlaybackRequest.Source> one=projection.project(Collections.singletonList(ao));
        List<PlaybackRequest.Source> two=projection.project(Arrays.asList(ao,outcome(b,ProviderOutcome.Status.SUCCESS,br,"")));
        assertSame(one.get(0),two.get(0));
        assertNotSame(two.get(0),PlaybackRequest.ownedSources(Collections.singletonList(ao)).get(0));
        List<PlaybackRequest.Source> remaining=projection.project(Arrays.asList(
                outcome(a,ProviderOutcome.Status.CANCELLED,ar,""),outcome(b,ProviderOutcome.Status.SUCCESS,br,"")));
        assertEquals(1,remaining.size());assertSame(two.get(1),remaining.get(0));
        projection.clear();
    }
    @Test public void constrainedBudgetRetainsLaterProviderContribution() throws Exception{
        MediaProvider a=provider("cs3:a","A"),b=provider("stremio-b","B");
        List<ProviderLinkCandidate> candidates=new ArrayList<>();
        for(int i=0;i<30;i++)candidates.add(new ProviderLinkCandidate("link"+i,"Fixture","Internal",
                "https://example.invalid/video"+i+".mp4","",720,"VIDEO","",Collections.emptyMap()));
        UnifiedPlaybackDiscovery.OwnedResult many=new UnifiedPlaybackDiscovery.OwnedResult(
                new ResolvedProviderTarget(a,"fixture","payload"),
                new ProviderLinkResult(true,candidates,Collections.emptyList(),""));
        List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes=Arrays.asList(
                outcome(a,ProviderOutcome.Status.SUCCESS,many,""),outcome(b,ProviderOutcome.Status.SUCCESS,result(b,false),""));
        java.lang.reflect.Method method=PlaybackRequest.class.getDeclaredMethod("fairOwnedSources",List.class,long.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<PlaybackRequest.Source> sources=(List<PlaybackRequest.Source>)method.invoke(null,outcomes,3000L);
        assertTrue(sources.size()<31);
        assertTrue(sources.stream().anyMatch(s->s.playbackOwner.provider==a));
        assertTrue(sources.stream().anyMatch(s->s.playbackOwner.provider==b));
    }
}

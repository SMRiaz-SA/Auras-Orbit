package com.auras.orbit.tvhome;

import org.junit.Test;
import static org.junit.Assert.*;

public class TvHomeContinuationPolicyTest {
    @Test public void movieRequiresRealProgressAndKnownDuration(){
        assertFalse(TvHomeContinuationPolicy.eligible("MOVIE","Title","",false,18000,600000,1));
        assertTrue(TvHomeContinuationPolicy.eligible("MOVIE","Title","",false,18001,600000,1));
        assertFalse(TvHomeContinuationPolicy.eligible("MOVIE","Title","",false,570000,600000,1));
        assertFalse(TvHomeContinuationPolicy.eligible("SERIES","Title","e1",false,120000,600000,1));
        assertTrue(TvHomeContinuationPolicy.eligible("SERIES","Title","e1",false,120001,600000,1));
        assertFalse(TvHomeContinuationPolicy.eligible("MOVIE","Title","",false,200000,0,1));
        assertFalse(TvHomeContinuationPolicy.eligible("MOVIE","Title","",false,600000,600000,1));
        assertFalse(TvHomeContinuationPolicy.eligible("MOVIE","Title","",false,200000,Long.MAX_VALUE,1));
    }
    @Test public void nextEpisodeNeedsExactIdentityNotInventedDuration(){
        assertTrue(TvHomeContinuationPolicy.eligible("SERIES","Title","e2",true,0,0,1));
        assertFalse(TvHomeContinuationPolicy.eligible("SERIES","Title","",true,0,0,1));
        assertFalse(TvHomeContinuationPolicy.eligible("MOVIE","Title","",true,0,0,1));
        assertFalse(TvHomeContinuationPolicy.eligible("SERIES","Title","e2",true,1,0,1));
    }
    @Test public void rejectUnsupportedAndUnidentifiedEntries(){
        assertFalse(TvHomeContinuationPolicy.eligible("LIVE","Title","",false,200000,600000,1));
        assertFalse(TvHomeContinuationPolicy.eligible("SERIES","Title","",false,200000,600000,1));
        assertFalse(TvHomeContinuationPolicy.eligible("MOVIE"," ","",false,200000,600000,1));
        assertFalse(TvHomeContinuationPolicy.eligible("MOVIE","Title","",false,200000,600000,0));
    }
}

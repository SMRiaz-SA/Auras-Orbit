package com.auras.orbit.player;

import org.junit.Test;
import static org.junit.Assert.*;

public class NextEpisodePreloadIdentityTest {
    @Test public void exactOwnerAndEpisodeRequiredEvenForIdenticalPayload() {
        Object owner = new Object();
        NextEpisodePreloadIdentity key = new NextEpisodePreloadIdentity(owner,"p","title","e2","shared");
        assertTrue(key.matches(owner,"p","title","e2","shared",0,100));
        assertFalse(key.matches(new Object(),"p","title","e2","shared",0,100));
        assertFalse(key.matches(owner,"other","title","e2","shared",0,100));
        assertFalse(key.matches(owner,"p","other","e2","shared",0,100));
        assertFalse(key.matches(owner,"p","title","e3","shared",0,100));
        assertFalse(key.matches(owner,"p","title","e2","different",0,100));
    }

    @Test public void finishedPreloadHasBoundedHandoffWindow() {
        Object owner = new Object();
        NextEpisodePreloadIdentity key = new NextEpisodePreloadIdentity(owner,"p","t","e","x");
        assertTrue(key.matches(owner,"p","t","e","x",100,60_099));
        assertFalse(key.matches(owner,"p","t","e","x",100,60_100));
        assertFalse(key.matches(owner,"p","t","e","x",100,99));
    }
}

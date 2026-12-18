package com.auras.orbit.tvhome;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class TvHomeRowReconcilerTest {
    @Test public void verificationRetryWaitsForBackoff(){
        assertEquals(60_000L,TvHomeRowReconciler.retryDelay(1000,1,61_000,1000));
        assertEquals(300_000L,TvHomeRowReconciler.retryDelay(5000,2,301_000,1000));
        assertEquals(1000L,TvHomeRowReconciler.retryDelay(1000,3,301_000,1000));
        assertEquals(1000L,TvHomeRowReconciler.retryDelay(1000,1,4_000_000,1000));
    }
    static final class Fake implements TvHomeRowReconciler.Port<String>{
        final Map<Long,TvHomeRowReconciler.Row> rows=new LinkedHashMap<>();
        final Map<Long,String> values=new HashMap<>();
        final Set<String> hidden=new HashSet<>();
        boolean current=true, silentDelete, silentUpdate, silentInsert, failRead, failSame;
        int readCount, writes, failReadAt=-1;
        boolean changeProfileOnRead, changeProfileOnDismissal;
        long next=100;
        void seed(long id,String key,String value){rows.put(id,new TvHomeRowReconciler.Row(id,key));values.put(id,value);}
        public List<TvHomeRowReconciler.Row> read(){
            readCount++;
            if(failRead||readCount==failReadAt)throw new IllegalStateException("lookup unavailable");
            if(changeProfileOnRead)current=false;
            return new ArrayList<>(rows.values());
        }
        public boolean current(){return current;}
        public boolean dismissed(String key){if(changeProfileOnDismissal)current=false;return hidden.contains(key);}
        public void delete(long id){writes++;if(!silentDelete){rows.remove(id);values.remove(id);}}
        public boolean same(long id,String expected){
            if(failSame)throw new IllegalStateException("read unavailable");
            return expected.equals(values.get(id));
        }
        public void update(long id,String expected){writes++;if(!silentUpdate)values.put(id,expected);}
        public void insert(String key,String expected){writes++;if(!silentInsert)seed(next++,key,expected);}
    }
    static void expectFailure(Runnable work){try{work.run();fail("Expected unconfirmed reconciliation");}catch(IllegalStateException expected){}}
    @Test public void unavailableInitialLookupPreservesExistingRows(){
        Fake f=new Fake();f.seed(1,"existing","art");f.failRead=true;
        expectFailure(()->TvHomeRowReconciler.reconcile(Collections.emptyMap(),f));
        assertEquals(0,f.writes);assertEquals("art",f.values.get(1L));
    }
    @Test public void optOutRequiresVerifiedDeletionAndRecovers(){
        Fake f=new Fake();f.seed(1,"existing","art");f.silentDelete=true;
        expectFailure(()->TvHomeRowReconciler.reconcile(Collections.emptyMap(),f));
        assertEquals(1,f.rows.size());f.silentDelete=false;
        TvHomeRowReconciler.reconcile(Collections.emptyMap(),f);assertTrue(f.rows.isEmpty());
    }
    @Test public void updateAndInsertMustBeReadBack(){
        Fake f=new Fake();f.seed(1,"existing","old");f.silentUpdate=true;
        Map<String,String> desired=Collections.singletonMap("existing","new");
        expectFailure(()->TvHomeRowReconciler.reconcile(desired,f));
        f.silentUpdate=false;TvHomeRowReconciler.reconcile(desired,f);
        assertEquals("new",f.values.get(1L));
        f.silentInsert=true;expectFailure(()->TvHomeRowReconciler.reconcile(Collections.singletonMap("next","art"),f));
        f.silentInsert=false;TvHomeRowReconciler.reconcile(Collections.singletonMap("next","art"),f);
        assertEquals(1,f.rows.size());
    }
    @Test public void duplicateCleanupPreservesExistingIdentity(){
        Fake f=new Fake();f.seed(1,"existing","old");f.seed(2,"existing","old");
        TvHomeRowReconciler.reconcile(Collections.singletonMap("existing","new"),f);
        assertEquals(Collections.singleton(1L),f.rows.keySet());assertEquals("new",f.values.get(1L));
    }
    @Test public void userDismissalNeverReinserts(){
        Fake f=new Fake();f.seed(1,"existing","old");f.hidden.add("existing");
        TvHomeRowReconciler.reconcile(Collections.singletonMap("existing","new"),f);
        assertTrue(f.rows.isEmpty());assertEquals(1,f.writes);
    }
    @Test public void profileTransitionAfterLookupStopsWrites(){
        Fake f=new Fake();f.seed(1,"existing","old");f.changeProfileOnRead=true;
        expectFailure(()->TvHomeRowReconciler.reconcile(Collections.singletonMap("existing","new"),f));
        assertEquals(0,f.writes);
    }
    @Test public void profileTransitionDuringDismissalLookupStopsWrites(){
        Fake f=new Fake();f.seed(1,"existing","old");f.hidden.add("existing");
        f.changeProfileOnDismissal=true;
        expectFailure(()->TvHomeRowReconciler.reconcile(Collections.singletonMap("existing","new"),f));
        assertEquals(0,f.writes);
        Fake empty=new Fake();empty.changeProfileOnDismissal=true;
        expectFailure(()->TvHomeRowReconciler.reconcile(Collections.singletonMap("next","art"),empty));
        assertEquals(0,empty.writes);
    }
    @Test public void readFailureDoesNotCauseBlindUpdate(){
        Fake f=new Fake();f.seed(1,"existing","old");f.failSame=true;
        expectFailure(()->TvHomeRowReconciler.reconcile(Collections.singletonMap("existing","new"),f));
        assertEquals(0,f.writes);
    }
    @Test public void failedFinalReadIsNotSuccessAndRetryIsIdempotent(){
        Fake f=new Fake();f.failReadAt=2;Map<String,String> desired=Collections.singletonMap("next","art");
        expectFailure(()->TvHomeRowReconciler.reconcile(desired,f));assertEquals(1,f.rows.size());
        TvHomeRowReconciler.reconcile(desired,f);assertEquals(1,f.writes);
    }
}

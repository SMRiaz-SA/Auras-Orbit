package com.auras.orbit.player;

import org.junit.Test;
import static org.junit.Assert.*;

public final class UnifiedOwnerRecoveryPolicyTest {
    @Test public void expiryResponsesPermitOneCurrentOwnerRefresh() {
        for (int status : new int[]{401,403,410}) assertTrue(UnifiedOwnerRecoveryPolicy.mayBeExpired(status));
        for (int status : new int[]{200,404,429,500}) assertFalse(UnifiedOwnerRecoveryPolicy.mayBeExpired(status));
        assertTrue(UnifiedOwnerRecoveryPolicy.mayRefresh(false,true,true,true,false));
        assertTrue(UnifiedOwnerRecoveryPolicy.mayRefresh(true,false,true,true,false));
        assertFalse(UnifiedOwnerRecoveryPolicy.mayRefresh(false,false,true,true,false));
        assertFalse(UnifiedOwnerRecoveryPolicy.mayRefresh(false,true,false,true,false));
        assertFalse(UnifiedOwnerRecoveryPolicy.mayRefresh(false,true,true,false,false));
        assertFalse(UnifiedOwnerRecoveryPolicy.mayRefresh(false,true,true,true,true));
    }
}

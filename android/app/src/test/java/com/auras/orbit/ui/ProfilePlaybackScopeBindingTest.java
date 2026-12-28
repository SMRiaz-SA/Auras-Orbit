package com.auras.orbit.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ProfilePlaybackScopeBindingTest {
    @Test public void playbackRequiresTheConfirmedVisibleAndActiveProfileToMatch() {
        assertTrue(ProfilePlaybackScopeBinding.isCurrent(
                "profile-a", "profile-a", "profile-a", true, false));

        assertFalse("a request cannot use another profile than the visible shell",
                ProfilePlaybackScopeBinding.isCurrent(
                        "profile-a", "profile-b", "profile-a", true, false));
        assertFalse("a request cannot use a profile that stopped being active",
                ProfilePlaybackScopeBinding.isCurrent(
                        "profile-a", "profile-a", "profile-b", true, false));
        assertFalse("an unconfirmed picker selection cannot create a playback scope",
                ProfilePlaybackScopeBinding.isCurrent(
                        "profile-a", "profile-a", "profile-a", false, false));
        assertFalse("a pending profile switch cannot create a playback scope",
                ProfilePlaybackScopeBinding.isCurrent(
                        "profile-a", "profile-a", "profile-a", true, true));
        assertFalse(ProfilePlaybackScopeBinding.isCurrent(null, null, null, true, false));
        assertFalse(ProfilePlaybackScopeBinding.isCurrent(" ", " ", " ", true, false));
    }
}

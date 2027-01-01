package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeRuntimeCacheTest {
    @Test
    void profileCacheRequiresNonNullMatchingWorld() {
        assertFalse(BridgeRuntime.profileCacheMatches(null, null));
        assertFalse(BridgeRuntime.profileCacheMatches(null, "world"));
        assertFalse(BridgeRuntime.profileCacheMatches("world", null));
        assertFalse(BridgeRuntime.profileCacheMatches("world", "other"));
        assertTrue(BridgeRuntime.profileCacheMatches("world", "world"));
    }
}
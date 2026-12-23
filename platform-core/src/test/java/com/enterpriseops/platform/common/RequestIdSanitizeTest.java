package com.enterpriseops.platform.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestIdSanitizeTest {

    @Test
    void keepsSafeRequestIdUnchanged() {
        assertEquals("req-1_2026.a", RequestIdFilter.sanitize("req-1_2026.a"));
    }

    @Test
    void regeneratesRequestIdWithIllegalCharacters() {
        String result = RequestIdFilter.sanitize("req/1\n evil");
        assertFalse(result.contains("/"));
        assertFalse(result.contains("\n"));
        assertTrue(result.matches("[A-Za-z0-9._-]{1,64}"));
    }

    @Test
    void regeneratesNullOrBlankRequestId() {
        assertTrue(RequestIdFilter.sanitize(null).matches("[A-Za-z0-9._-]{1,64}"));
        assertTrue(RequestIdFilter.sanitize("   ").matches("[A-Za-z0-9._-]{1,64}"));
    }
}

package com.enterpriseops.platform.service;

import com.enterpriseops.platform.dto.QueryRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestCanonicalizerTest {

    private final RequestCanonicalizer canonicalizer = new RequestCanonicalizer();

    @Test
    void sameParametersProduceStableFingerprintRegardlessOfOrder() {
        QueryRequest a = request(List.of("status", "category"), "paid", 100);
        QueryRequest b = request(List.of("category", "status"), "paid", 100);

        assertEquals(canonicalizer.fingerprint(a, "tenant:1"),
                canonicalizer.fingerprint(b, "tenant:1"));
    }

    @Test
    void differentParametersProduceDifferentFingerprint() {
        QueryRequest base = request(List.of("status"), "paid", 100);
        QueryRequest differentFilter = request(List.of("status"), "rejected", 100);
        QueryRequest differentLimit = request(List.of("status"), "paid", 200);
        QueryRequest differentGroupBy = request(List.of("category"), "paid", 100);

        String baseFp = canonicalizer.fingerprint(base, "tenant:1");
        assertNotEquals(baseFp, canonicalizer.fingerprint(differentFilter, "tenant:1"));
        assertNotEquals(baseFp, canonicalizer.fingerprint(differentLimit, "tenant:1"));
        assertNotEquals(baseFp, canonicalizer.fingerprint(differentGroupBy, "tenant:1"));
    }

    @Test
    void differentScopeProducesDifferentFingerprint() {
        QueryRequest base = request(List.of("status"), "paid", 100);
        assertNotEquals(canonicalizer.fingerprint(base, "tenant:1"),
                canonicalizer.fingerprint(base, "tenant:2"));
    }

    @Test
    void fingerprintIsShortAndHex() {
        String fp = canonicalizer.fingerprint(request(List.of("status"), "paid", 100), "tenant:1");
        assertEquals(16, fp.length());
        assertTrue(fp.matches("[0-9a-f]{16}"));
    }

    private QueryRequest request(List<String> groupBy, String status, int limit) {
        return new QueryRequest("req-1", "orders", groupBy,
                List.of(new QueryRequest.QueryFilter("status", "=", status)),
                new QueryRequest.TimeRange(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)),
                limit, null);
    }
}

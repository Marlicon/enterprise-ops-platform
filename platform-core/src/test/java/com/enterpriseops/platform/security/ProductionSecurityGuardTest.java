package com.enterpriseops.platform.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProductionSecurityGuardTest {

    private static final String STRONG_SECRET = "a-strong-secret-value-2026";

    @Test
    void rejectsDefaultDatabasePassword() {
        ProductionSecurityGuard guard = new ProductionSecurityGuard(
                "change-me", STRONG_SECRET, false);
        assertThrows(IllegalStateException.class, guard::verify);
    }

    @Test
    void rejectsMissingRedisPassword() {
        ProductionSecurityGuard guard = new ProductionSecurityGuard(
                STRONG_SECRET, "", false);
        assertThrows(IllegalStateException.class, guard::verify);
    }

    @Test
    void rejectsLegacyNoopFlag() {
        ProductionSecurityGuard guard = new ProductionSecurityGuard(
                STRONG_SECRET, STRONG_SECRET, true);
        assertThrows(IllegalStateException.class, guard::verify);
    }

    @Test
    void passesWithStrongSecretsAndNoopDisabled() {
        ProductionSecurityGuard guard = new ProductionSecurityGuard(
                STRONG_SECRET, STRONG_SECRET, false);
        assertDoesNotThrow(guard::verify);
    }
}

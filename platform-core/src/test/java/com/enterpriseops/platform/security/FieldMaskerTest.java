package com.enterpriseops.platform.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FieldMaskerTest {

    private final FieldMasker masker = new FieldMasker();

    @Test
    void keepsOnlyTheFirstAndLastTwoCharacters() {
        assertEquals("ab****yz", masker.mask("abcdefghyz"));
    }

    @Test
    void fullyMasksShortValues() {
        assertEquals("****", masker.mask("1234"));
    }
}

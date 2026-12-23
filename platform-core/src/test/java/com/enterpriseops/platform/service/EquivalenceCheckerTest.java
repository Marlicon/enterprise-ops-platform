package com.enterpriseops.platform.service;

import com.enterpriseops.platform.parser.AstNormalizer;
import com.enterpriseops.platform.parser.SqlPolicyValidator;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EquivalenceCheckerTest {

    private final SqlPolicyValidator validator = new SqlPolicyValidator();
    private final EquivalenceChecker checker = new EquivalenceChecker(new AstNormalizer());

    @Test
    void acceptsEquivalentFormatting() {
        var candidate = validator.validate(
                "select status from sales_order limit 10",
                Set.of("sales_order"), Set.of("status"));

        assertDoesNotThrow(() -> checker.assertEquivalent(
                "SELECT status FROM sales_order LIMIT 10", candidate));
    }

    @Test
    void rejectsDifferentMetricShape() {
        var candidate = validator.validate(
                "SELECT manager_id FROM sales_order LIMIT 10",
                Set.of("sales_order"), Set.of("manager_id"));

        assertThrows(GatewayException.class, () -> checker.assertEquivalent(
                "SELECT status FROM sales_order LIMIT 10", candidate));
    }
}

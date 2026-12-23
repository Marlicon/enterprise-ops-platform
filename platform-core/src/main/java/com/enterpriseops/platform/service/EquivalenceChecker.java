package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.parser.AstNormalizer;
import com.enterpriseops.platform.parser.SqlPolicyValidator.ValidatedSql;
import org.springframework.stereotype.Component;

@Component
public class EquivalenceChecker {

    private final AstNormalizer normalizer;

    public EquivalenceChecker(AstNormalizer normalizer) {
        this.normalizer = normalizer;
    }

    public boolean isEquivalent(String baselineSql, ValidatedSql candidate) {
        String baseline = canonicalize(baselineSql);
        String actual = normalizer.normalize(candidate.statement());
        if (!baseline.equals(actual)) {
            throw new GatewayException(ErrorCode.METRIC_DRIFT,
                    "candidate SQL is outside the supported equivalence boundary");
        }
        return true;
    }

    public void assertEquivalent(String baselineSql, ValidatedSql candidate) {
        isEquivalent(baselineSql, candidate);
    }

    private String canonicalize(String sql) {
        try {
            return normalizer.normalize(net.sf.jsqlparser.parser.CCJSqlParserUtil.parse(sql));
        } catch (Exception exception) {
            throw new GatewayException(ErrorCode.METRIC_DRIFT, "baseline SQL cannot be parsed", exception);
        }
    }
}

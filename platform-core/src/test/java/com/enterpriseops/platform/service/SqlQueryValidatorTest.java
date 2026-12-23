package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.SqlQueryException;
import com.enterpriseops.platform.common.SqlQueryReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M6 受限只读 SQL 校验器：白名单、子集、别名/反引号/大小写、LIMIT 规范化。 */
class SqlQueryValidatorTest {

    private final SqlQueryValidator validator = new SqlQueryValidator(new SqlQueryWhitelist());

    private SqlQueryValidator.ValidatedSql ok(String sql) {
        return validator.validate(sql, 100);
    }

    private SqlQueryException error(String sql) {
        return assertThrows(SqlQueryException.class, () -> validator.validate(sql, 100));
    }

    private void assertReason(SqlQueryReason expected, String sql) {
        assertEquals(expected, error(sql).reason(), "SQL: " + sql);
    }

    @Test
    void acceptsTheContractExampleWithJoinGroupHavingOrder() {
        SqlQueryValidator.ValidatedSql validated = ok(
                "SELECT e.region, COUNT(*) AS ticket_count FROM service_ticket t "
                        + "JOIN enterprise_customer e ON e.id = t.enterprise_id "
                        + "WHERE t.created_at >= '2026-01-01' AND t.created_at < '2026-10-01' "
                        + "GROUP BY e.region ORDER BY ticket_count DESC");
        assertEquals(List.of("service_ticket", "enterprise_customer"), validated.tables());
        assertEquals(List.of("region", "ticket_count"), validated.outputColumns());
        assertEquals(100, validated.resultLimit());
        assertNull(validated.sqlLimit());
        assertTrue(validated.executionSql().endsWith("LIMIT 101"), validated.executionSql());
    }

    @Test
    void acceptsLeftJoinDistinctCaseArithmeticAndFrozenFunctions() {
        SqlQueryValidator.ValidatedSql validated = ok(
                "SELECT DISTINCT t.region, ROUND(SUM(o.total_amount), 2) AS amount, "
                        + "CASE WHEN COUNT(*) > 0 THEN 'Y' ELSE 'N' END AS has_order, "
                        + "COALESCE(MAX(o.status), 'NONE') AS last_status "
                        + "FROM sales_order o LEFT JOIN enterprise_customer t ON t.id = o.enterprise_id "
                        + "WHERE o.ordered_at BETWEEN '2026-01-01' AND '2026-09-30' "
                        + "AND o.status IN ('APPROVED', 'COMPLETED') AND o.order_no LIKE 'SO-%' "
                        + "AND o.campaign_id IS NOT NULL AND o.manager_id NOT IN (1, 2) "
                        + "GROUP BY t.region HAVING SUM(o.total_amount) > 0 ORDER BY amount DESC LIMIT 10");
        assertEquals(List.of("sales_order", "enterprise_customer"), validated.tables());
        assertEquals(List.of("region", "amount", "has_order", "last_status"), validated.outputColumns());
        assertEquals(10, validated.resultLimit());
        assertEquals(10, validated.sqlLimit());
        assertTrue(validated.executionSql().endsWith("LIMIT 11"));
    }

    @Test
    void supportsDateFunctionsAndDistinctAggregates() {
        ok("SELECT DATE_FORMAT(o.ordered_at, '%Y-%m') AS m, YEAR(o.ordered_at) AS y, "
                + "QUARTER(o.ordered_at) AS q, MONTH(o.ordered_at) AS mo, DAY(o.ordered_at) AS d, "
                + "DATE(o.ordered_at) AS dt, ABS(o.quantity) AS qty, NULLIF(o.quantity, 0) AS nz, "
                + "COUNT(DISTINCT o.enterprise_id) AS ent_count, AVG(o.total_amount) AS avg_amt, "
                + "MIN(o.total_amount) AS min_amt, MAX(o.total_amount) AS max_amt "
                + "FROM sales_order o GROUP BY DATE_FORMAT(o.ordered_at, '%Y-%m'), YEAR(o.ordered_at), "
                + "QUARTER(o.ordered_at), MONTH(o.ordered_at), DAY(o.ordered_at), DATE(o.ordered_at), "
                + "ABS(o.quantity), NULLIF(o.quantity, 0)");
    }

    @Test
    void sqlLimitIsKeptWhenSmallerAndClampedWhenLarger() {
        SqlQueryValidator.ValidatedSql keep = ok("SELECT id FROM sales_order LIMIT 5");
        assertEquals(5, keep.resultLimit());
        assertEquals(5, keep.sqlLimit());
        assertTrue(keep.executionSql().endsWith("LIMIT 6"));

        SqlQueryValidator.ValidatedSql clamp = validator.validate("SELECT id FROM sales_order LIMIT 500", 200);
        assertEquals(200, clamp.resultLimit());
        assertEquals(500, clamp.sqlLimit());
        assertTrue(clamp.executionSql().endsWith("LIMIT 201"));

        SqlQueryValidator.ValidatedSql bodySmaller = validator.validate("SELECT id FROM sales_order LIMIT 50", 20);
        assertEquals(20, bodySmaller.resultLimit());
        assertEquals(50, bodySmaller.sqlLimit());
        assertTrue(bodySmaller.executionSql().endsWith("LIMIT 21"));

        SqlQueryValidator.ValidatedSql noSqlLimit = validator.validate("SELECT id FROM sales_order", 200);
        assertEquals(200, noSqlLimit.resultLimit());
        assertTrue(noSqlLimit.executionSql().endsWith("LIMIT 201"));
    }

    @Test
    void rejectsInvalidBodyAndSqlLimits() {
        assertEquals(SqlQueryReason.SQL_LIMIT_INVALID,
                assertThrows(SqlQueryException.class, () -> validator.validate("SELECT id FROM sales_order", 0)).reason());
        assertEquals(SqlQueryReason.SQL_LIMIT_INVALID,
                assertThrows(SqlQueryException.class, () -> validator.validate("SELECT id FROM sales_order", 201)).reason());
        assertReason(SqlQueryReason.SQL_LIMIT_INVALID, "SELECT id FROM sales_order LIMIT -1");
        assertReason(SqlQueryReason.SQL_LIMIT_INVALID, "SELECT id FROM sales_order LIMIT 1 + 1");
        assertReason(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT id FROM sales_order LIMIT 5 OFFSET 2");
        assertReason(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT id FROM sales_order LIMIT 10, 5");
    }

    @Test
    void scansCommentsAndMultipleStatementsBeforeParsing() {
        assertReason(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT id FROM sales_order -- comment");
        assertReason(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT id FROM sales_order /* comment */");
        assertReason(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT id FROM sales_order # comment");
        assertReason(SqlQueryReason.SQL_NOT_SINGLE_SELECT, "SELECT id FROM sales_order; SELECT id FROM sales_order");
        assertReason(SqlQueryReason.SQL_NOT_SINGLE_SELECT, "SELECT id FROM sales_order; DROP TABLE sales_order");
        // 字符串字面量里的 ; / -- / # 不是注释/多语句
        ok("SELECT id FROM service_ticket WHERE title = 'a; -- b # c'");
        // 末尾单独分号可接受
        ok("SELECT id FROM sales_order;");
    }

    @Test
    void rejectsEmptyTooLongAndUnparsableSql() {
        assertReason(SqlQueryReason.SQL_EMPTY, "   ");
        assertEquals(SqlQueryReason.SQL_EMPTY,
                assertThrows(SqlQueryException.class, () -> validator.validate(null, 100)).reason());
        assertEquals(SqlQueryReason.SQL_TOO_LONG,
                assertThrows(SqlQueryException.class, () -> validator.validate("SELECT id FROM sales_order " + "x".repeat(8001), 100)).reason());
        assertReason(SqlQueryReason.SQL_PARSE_ERROR, "SELEC id FROM sales_order");
        assertReason(SqlQueryReason.SQL_PARSE_ERROR, "SELECT FROM WHERE");
        assertReason(SqlQueryReason.SQL_PARSE_ERROR, "SELECT id FROM sales_order WHERE title = 'unterminated");
    }

    static Stream<Arguments> rejectedStatements() {
        return Stream.of(
                Arguments.of(SqlQueryReason.SQL_NOT_SINGLE_SELECT, "DELETE FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_NOT_SINGLE_SELECT, "UPDATE sales_order SET status = 'X' WHERE id = 1"),
                Arguments.of(SqlQueryReason.SQL_NOT_SINGLE_SELECT, "INSERT INTO sales_order (id) VALUES (1)"),
                Arguments.of(SqlQueryReason.SQL_NOT_SINGLE_SELECT, "DROP TABLE sales_order"),
                Arguments.of(SqlQueryReason.SQL_NOT_SINGLE_SELECT, "SHOW TABLES"),
                Arguments.of(SqlQueryReason.SQL_NOT_SINGLE_SELECT, "EXPLAIN SELECT id FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "WITH t AS (SELECT id FROM sales_order) SELECT id FROM t"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "SELECT id FROM sales_order UNION SELECT id FROM service_ticket"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "SELECT id FROM sales_order WHERE enterprise_id IN (SELECT id FROM enterprise_customer)"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "SELECT id FROM sales_order WHERE EXISTS (SELECT 1 FROM service_ticket)"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "SELECT id, (SELECT COUNT(*) FROM service_ticket) AS n FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "SELECT x.id FROM (SELECT id FROM sales_order) x"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "SELECT ROW_NUMBER() OVER (ORDER BY id) AS rn FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT id FROM sales_order FOR UPDATE"),
                // JSqlParser 4.9 对 INTO OUTFILE 直接解析失败 → SQL_PARSE_ERROR（同样在执行前拒绝）
                Arguments.of(SqlQueryReason.SQL_PARSE_ERROR, "SELECT id FROM sales_order INTO OUTFILE '/tmp/x'"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "SELECT id FROM sales_order RIGHT JOIN service_ticket t ON t.id = sales_order.id"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT id FROM sales_order CROSS JOIN service_ticket t"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT id FROM sales_order NATURAL JOIN service_ticket t"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "SELECT sales_order.id FROM sales_order JOIN service_ticket t USING (id)"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT CAST(id AS CHAR) AS x FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT id FROM sales_order WHERE id = 1 XOR id = 2"),
                Arguments.of(SqlQueryReason.SQL_TABLE_NOT_ALLOWED, "SELECT id FROM agent_metric_daily"),
                Arguments.of(SqlQueryReason.SQL_TABLE_NOT_ALLOWED, "SELECT metric_id FROM agent_runtime_anomaly"),
                Arguments.of(SqlQueryReason.SQL_TABLE_NOT_ALLOWED, "SELECT id FROM user_saved_view"),
                Arguments.of(SqlQueryReason.SQL_TABLE_NOT_ALLOWED, "SELECT id FROM business_db.sales_order"),
                Arguments.of(SqlQueryReason.SQL_TABLE_NOT_ALLOWED, "SELECT table_name FROM information_schema.tables"),
                Arguments.of(SqlQueryReason.SQL_TABLE_NOT_ALLOWED, "SELECT id FROM not_a_real_table"),
                Arguments.of(SqlQueryReason.SQL_TABLE_NOT_ALLOWED, "SELECT 1"),
                Arguments.of(SqlQueryReason.SQL_SELECT_STAR_NOT_ALLOWED, "SELECT * FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_SELECT_STAR_NOT_ALLOWED, "SELECT s.* FROM sales_order s"),
                Arguments.of(SqlQueryReason.SQL_SELECT_STAR_NOT_ALLOWED, "SELECT SUM(*) FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_SELECT_STAR_NOT_ALLOWED, "SELECT COUNT(t.*) FROM service_ticket t"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "SELECT password_hash FROM user_account"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "SELECT u.password_hash FROM user_account u"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "SELECT u.`password_hash` FROM `user_account` AS `u`"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "SELECT U.PASSWORD_HASH FROM USER_ACCOUNT U"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "SELECT l.contact_phone FROM sales_lead l"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "SELECT cv.source_path FROM contract_version cv"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "SELECT cv.tables_json FROM contract_version cv"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "SELECT password_hash AS x FROM user_account"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "SELECT no_such_column FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED,
                        "SELECT id FROM sales_order o JOIN service_contract c ON c.order_id = o.id"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED,
                        "SELECT x.id FROM sales_order s WHERE x.id = 1"),
                Arguments.of(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED,
                        "SELECT sales_order.id FROM sales_order s"),
                Arguments.of(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "SELECT SLEEP(1) AS x FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "SELECT NOW() AS x FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "SELECT CURDATE() AS x FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "SELECT LOAD_FILE('/etc/passwd') AS x FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "SELECT RAND() AS x FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "SELECT USER() AS x FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "SELECT GROUP_CONCAT(id) AS x FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "SELECT CONCAT(id, '-', order_no) AS x FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_DUPLICATE_COLUMN, "SELECT id, id FROM sales_order"),
                Arguments.of(SqlQueryReason.SQL_DUPLICATE_COLUMN, "SELECT id AS x, order_no AS x FROM sales_order")
        );
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("rejectedStatements")
    void rejectsForbiddenSqlWithMachineReadableReason(SqlQueryReason expected, String sql) {
        assertReason(expected, sql);
    }

    @Test
    void allowsQualifiedAliasesBackticksCaseAndSelectAliasesInOrderByHavingGroupBy() {
        ok("SELECT S.id, S.order_no FROM `sales_order` AS `S` WHERE `S`.`status` = 'APPROVED' "
                + "ORDER BY S.id DESC");
        ok("SELECT o.enterprise_id AS ent, COUNT(*) AS cnt FROM sales_order o "
                + "GROUP BY ent HAVING cnt > 1 ORDER BY cnt DESC");
        ok("SELECT u.id, u.username, u.display_name FROM user_account u WHERE u.status = 'ACTIVE'");
        ok("SELECT l.contact_name FROM sales_lead l WHERE l.stage = 'NEW'");
        ok("SELECT c.text FROM contract_clause c WHERE c.version_id = 'V1'");
    }

    @Test
    void derivesUnaliasedOutputNamesAndRejectsAliasQualifiedColumnBypass() {
        SqlQueryValidator.ValidatedSql derived = ok("SELECT COUNT(*), SUM(total_amount) FROM sales_order");
        assertEquals(List.of("COUNT(*)", "SUM(total_amount)"), derived.outputColumns());

        SqlQueryValidator.ValidatedSql aliased = ok("SELECT o.status AS status FROM sales_order o");
        assertEquals(List.of("status"), aliased.outputColumns());
    }

    @Test
    void whitelistCoversExactlyDictionaryAllowlist() {
        SqlQueryWhitelist whitelist = new SqlQueryWhitelist();
        assertEquals(16, whitelist.allTables().size());
        assertTrue(whitelist.allTables().containsAll(List.of("enterprise_customer", "product_package",
                "marketing_campaign", "sales_lead", "sales_order", "service_contract", "service_ticket",
                "ticket_satisfaction", "user_account", "user_role", "customer_manager_assignment",
                "contract_document", "contract_version", "contract_clause", "contract_sla_term", "contract_penalty_tier")));
        assertTrue(!whitelist.allTables().contains("agent_metric_daily"));
        assertEquals(5, whitelist.aggregateFunctions().size());
        assertEquals(10, whitelist.scalarFunctions().size());
        assertTrue(whitelist.isColumnAllowed("user_account", "username"));
        assertTrue(!whitelist.isColumnAllowed("user_account", "password_hash"));
        assertTrue(whitelist.isColumnAllowed("contract_clause", "text"));
        assertEquals("2026-09-30", whitelist.dataAsOf());
        assertEquals("sentinelops_data_v2", whitelist.datasetVersion());
    }
}

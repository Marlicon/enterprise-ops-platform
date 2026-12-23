package com.enterpriseops.platform.service;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 锁定订单与工单状态机的全部边界，防止业务完整性改造引入非法流转。
 */
class StatusMachineTest {

    @Nested
    class SalesOrderBoundaries {

        @Test
        void onlyPendingOrdersCanBeApproved() {
            assertTrue(SalesOrderStatus.canApprove("PENDING_APPROVAL"));
            assertFalse(SalesOrderStatus.canApprove("APPROVED"));
            assertFalse(SalesOrderStatus.canApprove("REJECTED"));
        }

        @Test
        void onlyPendingOrdersCanBeRejected() {
            assertTrue(SalesOrderStatus.canReject("PENDING_APPROVAL"));
            assertFalse(SalesOrderStatus.canReject("APPROVED"));
            assertFalse(SalesOrderStatus.canReject("REJECTED"));
        }

        @Test
        void unknownNullOrLowercaseStatusIsNeverProcessable() {
            assertFalse(SalesOrderStatus.canApprove(null));
            assertFalse(SalesOrderStatus.canReject(null));
            assertFalse(SalesOrderStatus.canApprove(""));
            assertFalse(SalesOrderStatus.canReject("UNKNOWN"));
            assertFalse(SalesOrderStatus.canApprove("pending_approval"));
        }
    }

    @Nested
    class ServiceTicketBoundaries {

        @Test
        void allowsEveryAdjacentTransition() {
            assertTrue(ServiceTicketStatus.canTransition("OPEN", "IN_PROGRESS"));
            assertTrue(ServiceTicketStatus.canTransition("IN_PROGRESS", "RESOLVED"));
            assertTrue(ServiceTicketStatus.canTransition("RESOLVED", "CLOSED"));
        }

        @Test
        void rejectsSkippedTransitions() {
            assertFalse(ServiceTicketStatus.canTransition("OPEN", "RESOLVED"));
            assertFalse(ServiceTicketStatus.canTransition("OPEN", "CLOSED"));
            assertFalse(ServiceTicketStatus.canTransition("IN_PROGRESS", "CLOSED"));
        }

        @Test
        void rejectsBackwardTransitions() {
            assertFalse(ServiceTicketStatus.canTransition("IN_PROGRESS", "OPEN"));
            assertFalse(ServiceTicketStatus.canTransition("RESOLVED", "IN_PROGRESS"));
            assertFalse(ServiceTicketStatus.canTransition("CLOSED", "RESOLVED"));
        }

        @Test
        void rejectsSelfTransitionsAndClosedAsTerminal() {
            assertFalse(ServiceTicketStatus.canTransition("OPEN", "OPEN"));
            assertFalse(ServiceTicketStatus.canTransition("IN_PROGRESS", "IN_PROGRESS"));
            assertFalse(ServiceTicketStatus.canTransition("RESOLVED", "RESOLVED"));
            assertFalse(ServiceTicketStatus.canTransition("CLOSED", "CLOSED"));
        }

        @Test
        void unknownNullOrLowercaseStatusIsNeverTransitionable() {
            assertFalse(ServiceTicketStatus.canTransition("UNKNOWN", "CLOSED"));
            assertFalse(ServiceTicketStatus.canTransition("OPEN", "UNKNOWN"));
            assertFalse(ServiceTicketStatus.canTransition(null, "CLOSED"));
            assertFalse(ServiceTicketStatus.canTransition("OPEN", null));
            assertFalse(ServiceTicketStatus.canTransition(null, null));
            assertFalse(ServiceTicketStatus.canTransition("", "IN_PROGRESS"));
            assertFalse(ServiceTicketStatus.canTransition("open", "IN_PROGRESS"));
        }
    }
}

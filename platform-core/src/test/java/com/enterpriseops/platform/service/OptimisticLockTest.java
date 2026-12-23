package com.enterpriseops.platform.service;

import com.enterpriseops.platform.entity.SalesOrder;
import com.enterpriseops.platform.entity.ServiceTicket;
import com.enterpriseops.platform.mapper.SalesOrderMapper;
import com.enterpriseops.platform.mapper.ServiceTicketMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T1.5 乐观锁：带 version 的实体必须走 CAS；版本被并发改变时更新影响 0 行，抛业务异常。
 */
class OptimisticLockTest {

    @Test
    void orderApproveUsesCasWithExpectedVersion() {
        SalesOrderMapper mapper = mock(SalesOrderMapper.class);
        ServiceContractService contractService = mock(ServiceContractService.class);
        SalesOrder order = new SalesOrder();
        order.setId(1L);
        order.setStatus("PENDING_APPROVAL");
        order.setVersion(3);
        when(mapper.findById(1L)).thenReturn(order);
        when(mapper.updatePendingStatusCas(1L, "APPROVED", 3)).thenReturn(1);

        var result = new SalesOrderService(mapper, contractService, null).approve(1L);

        assertEquals("APPROVED", result.getStatus());
    }

    @Test
    void orderApproveRejectsStaleVersion() {
        SalesOrderMapper mapper = mock(SalesOrderMapper.class);
        ServiceContractService contractService = mock(ServiceContractService.class);
        SalesOrder order = new SalesOrder();
        order.setId(1L);
        order.setStatus("PENDING_APPROVAL");
        order.setVersion(3);
        when(mapper.findById(1L)).thenReturn(order);
        when(mapper.updatePendingStatusCas(1L, "APPROVED", 3)).thenReturn(0);

        assertThrows(GatewayException.class,
                () -> new SalesOrderService(mapper, contractService, null).approve(1L));
    }

    @Test
    void ticketTransitionUsesCasWithExpectedVersion() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        ServiceTicket ticket = new ServiceTicket();
        ticket.setId(1L);
        ticket.setStatus("OPEN");
        ticket.setVersion(5);
        when(mapper.findById(1L)).thenReturn(ticket);
        when(mapper.transitionCas(1L, "OPEN", "IN_PROGRESS", 5)).thenReturn(1);

        var result = new ServiceTicketService(mapper, null).transition(1L, "IN_PROGRESS");

        assertEquals("IN_PROGRESS", result.getStatus());
    }

    @Test
    void ticketTransitionRejectsStaleVersion() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        ServiceTicket ticket = new ServiceTicket();
        ticket.setId(1L);
        ticket.setStatus("OPEN");
        ticket.setVersion(5);
        when(mapper.findById(1L)).thenReturn(ticket);
        when(mapper.transitionCas(1L, "OPEN", "IN_PROGRESS", 5)).thenReturn(0);

        assertThrows(GatewayException.class,
                () -> new ServiceTicketService(mapper, null).transition(1L, "IN_PROGRESS"));
    }
}

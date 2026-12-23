package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.entity.ServiceTicket;
import com.enterpriseops.platform.mapper.ServiceTicketMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 满意度提交契约：只有已关闭、未评价、分数合法的工单可提交。
 * 每种拒绝原因对应独立错误码，供前端直接展示中文提示。
 */
class SatisfactionContractTest {

    private ServiceTicketMapper mapperWithTicket(String status, int satisfactionCount) {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        ServiceTicket ticket = new ServiceTicket();
        ticket.setId(1L);
        ticket.setStatus(status);
        when(mapper.findById(1L)).thenReturn(ticket);
        when(mapper.countSatisfaction(1L)).thenReturn(satisfactionCount);
        return mapper;
    }

    @Test
    void rejectsOpenTicketWithDedicatedCode() {
        var mapper = mapperWithTicket("OPEN", 0);
        var exception = assertThrows(GatewayException.class,
                () -> new ServiceTicketService(mapper, null).rate(1L, 5, null));
        assertEquals(ErrorCode.TICKET_NOT_CLOSED, exception.errorCode());
        verify(mapper, never()).insertSatisfaction(1L, 5, null);
    }

    @Test
    void rejectsResolvedTicketWithDedicatedCode() {
        var mapper = mapperWithTicket("RESOLVED", 0);
        var exception = assertThrows(GatewayException.class,
                () -> new ServiceTicketService(mapper, null).rate(1L, 5, null));
        assertEquals(ErrorCode.TICKET_NOT_CLOSED, exception.errorCode());
    }

    @Test
    void rejectsOutOfRangeScoreWithDedicatedCode() {
        var mapper = mapperWithTicket("CLOSED", 0);
        var exception = assertThrows(GatewayException.class,
                () -> new ServiceTicketService(mapper, null).rate(1L, 6, null));
        assertEquals(ErrorCode.SATISFACTION_SCORE_INVALID, exception.errorCode());
        verify(mapper, never()).insertSatisfaction(1L, 6, null);
    }

    @Test
    void rejectsZeroScore() {
        var mapper = mapperWithTicket("CLOSED", 0);
        var exception = assertThrows(GatewayException.class,
                () -> new ServiceTicketService(mapper, null).rate(1L, 0, null));
        assertEquals(ErrorCode.SATISFACTION_SCORE_INVALID, exception.errorCode());
    }

    @Test
    void rejectsDuplicatedRatingWithDedicatedCode() {
        var mapper = mapperWithTicket("CLOSED", 1);
        var exception = assertThrows(GatewayException.class,
                () -> new ServiceTicketService(mapper, null).rate(1L, 5, null));
        assertEquals(ErrorCode.TICKET_ALREADY_RATED, exception.errorCode());
        verify(mapper, never()).insertSatisfaction(1L, 5, null);
    }

    @Test
    void acceptsClosedUnratedTicket() {
        var mapper = mapperWithTicket("CLOSED", 0);
        new ServiceTicketService(mapper, null).rate(1L, 4, "满意");
        verify(mapper).insertSatisfaction(1L, 4, "满意");
    }
}

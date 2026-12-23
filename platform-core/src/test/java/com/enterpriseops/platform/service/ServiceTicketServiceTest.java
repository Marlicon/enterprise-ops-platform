package com.enterpriseops.platform.service;

import com.enterpriseops.platform.entity.ServiceTicket;
import com.enterpriseops.platform.mapper.ServiceTicketMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

class ServiceTicketServiceTest {

    @Test
    void returnsTicketPage() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        ServiceTicket ticket = new ServiceTicket();
        ticket.setId(1L);
        when(mapper.find(1L, "OPEN", null, 20, 20)).thenReturn(java.util.List.of(ticket));
        when(mapper.count(1L, "OPEN", null)).thenReturn(21L);

        var result = new ServiceTicketService(mapper, null).find(1L, "OPEN", null, 2, 20);

        assertEquals(1, result.items().size());
        assertEquals(21L, result.total());
        assertEquals(2, result.page());
    }

    @Test
    void filtersTicketsByContract() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        ServiceTicket ticket = new ServiceTicket();
        ticket.setId(1L);
        when(mapper.findByContract(1L, "OPEN", null, 9L, 20, 0))
                .thenReturn(java.util.List.of(ticket));
        when(mapper.countByContract(1L, "OPEN", null, 9L)).thenReturn(1L);

        var result = new ServiceTicketService(mapper, null).find(1L, "OPEN", null, 9L, 1, 20);

        assertEquals(1, result.items().size());
        assertEquals(1L, result.total());
    }

    @Test
    void rejectsUnknownTicket() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        when(mapper.findById(999L)).thenReturn(null);

        assertThrows(GatewayException.class,
                () -> new ServiceTicketService(mapper, null).findById(999L));
    }

    @Test
    void allowsOnlyNextTicketState() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        ServiceTicket ticket = new ServiceTicket();
        ticket.setId(1L);
        ticket.setStatus("OPEN");
        when(mapper.findById(1L)).thenReturn(ticket);
        when(mapper.transition(1L, "OPEN", "IN_PROGRESS")).thenReturn(1);

        var result = new ServiceTicketService(mapper, null).transition(1L, "IN_PROGRESS");

        assertEquals("IN_PROGRESS", result.getStatus());
        verify(mapper).transition(1L, "OPEN", "IN_PROGRESS");
    }

    @Test
    void rejectsSkippingTicketState() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        ServiceTicket ticket = new ServiceTicket();
        ticket.setId(1L);
        ticket.setStatus("OPEN");
        when(mapper.findById(1L)).thenReturn(ticket);

        assertThrows(GatewayException.class,
                () -> new ServiceTicketService(mapper, null).transition(1L, "CLOSED"));
    }
}

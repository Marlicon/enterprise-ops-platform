package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.dto.CreateTicketRequest;
import com.enterpriseops.platform.entity.ServiceTicket;
import com.enterpriseops.platform.entity.TicketIdempotency;
import com.enterpriseops.platform.mapper.TicketIdempotencyMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TicketIdempotencyServiceTest {

    private final TicketIdempotencyMapper mapper = mock(TicketIdempotencyMapper.class);
    private final ServiceTicketService ticketService = mock(ServiceTicketService.class);
    private final TicketIdempotencyService subject =
            new TicketIdempotencyService(mapper, ticketService);

    private static ServiceTicket ticket(long id) {
        ServiceTicket ticket = new ServiceTicket();
        ticket.setId(id);
        return ticket;
    }

    @Test
    void noKeyCreatesNormally() {
        ServiceTicket created = ticket(1L);
        ServiceTicket result = subject.createIdempotent(7L, null, "hash", () -> created);
        assertEquals(1L, result.getId());
        verify(mapper, never()).find(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void sameKeyAndPayloadReplaysOriginalTicket() {
        TicketIdempotency record = new TicketIdempotency();
        record.setTicketId(11L);
        record.setRequestHash("hash");
        when(mapper.find(7L, "k1")).thenReturn(record);
        when(ticketService.findById(11L)).thenReturn(ticket(11L));

        ServiceTicket result = subject.createIdempotent(7L, "k1", "hash", () -> ticket(99L));

        assertEquals(11L, result.getId());
        verify(mapper).find(7L, "k1");
        verify(mapper, never()).insertIgnore(7L, "k1", "hash", 11L);
    }

    @Test
    void sameKeyDifferentPayloadRejects() {
        TicketIdempotency record = new TicketIdempotency();
        record.setTicketId(11L);
        record.setRequestHash("old-hash");
        when(mapper.find(7L, "k1")).thenReturn(record);

        GatewayException error = assertThrows(GatewayException.class,
                () -> subject.createIdempotent(7L, "k1", "new-hash", () -> ticket(99L)));

        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, error.errorCode());
    }

    @Test
    void newKeyCreatesAndClaimsTicket() {
        when(mapper.insertIgnore(7L, "k1", "hash", 1L)).thenReturn(1);
        ServiceTicket result = subject.createIdempotent(7L, "k1", "hash", () -> ticket(1L));
        assertEquals(1L, result.getId());
        verify(mapper).insertIgnore(7L, "k1", "hash", 1L);
    }

    @Test
    void concurrentClaimRejectsWithoutDuplicate() {
        when(mapper.insertIgnore(7L, "k1", "hash", 1L)).thenReturn(0);
        GatewayException error = assertThrows(GatewayException.class,
                () -> subject.createIdempotent(7L, "k1", "hash", () -> ticket(1L)));
        assertEquals(ErrorCode.IDEMPOTENCY_IN_PROGRESS, error.errorCode());
        assertEquals(true, error.errorCode().retryable());
    }

    @Test
    void overlongKeyRejects() {
        String key = "x".repeat(129);
        GatewayException error = assertThrows(GatewayException.class,
                () -> subject.createIdempotent(7L, key, "hash", () -> ticket(1L)));
        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode());
        verify(mapper, never()).find(7L, key);
    }

    @Test
    void fingerprintChangesWithPayload() {
        CreateTicketRequest base = new CreateTicketRequest(
                1L, 2L, "title", "description", "IOT", "HIGH");
        CreateTicketRequest changed = new CreateTicketRequest(
                1L, 2L, "title", "description", "IOT", "LOW");
        String first = TicketIdempotencyService.fingerprint(1L, base);
        String second = TicketIdempotencyService.fingerprint(1L, changed);
        assertEquals(64, first.length());
        assertNotEquals(first, second);
        assertEquals(first, TicketIdempotencyService.fingerprint(1L, base));
    }
}

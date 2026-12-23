package com.enterpriseops.platform.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TicketSlaPolicyTest {

    @Test
    void mapsEveryPriorityToItsSlaWindow() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 4, 10, 0);
        assertEquals(now.plusHours(4), TicketSlaPolicy.deadline("URGENT", now));
        assertEquals(now.plusHours(8), TicketSlaPolicy.deadline("HIGH", now));
        assertEquals(now.plusHours(24), TicketSlaPolicy.deadline("NORMAL", now));
        assertEquals(now.plusHours(72), TicketSlaPolicy.deadline("LOW", now));
    }

    @Test
    void rejectsUnsupportedPriority() {
        assertFalse(TicketSlaPolicy.isSupported("CRITICAL"));
        assertFalse(TicketSlaPolicy.isSupported(null));
        assertTrue(TicketSlaPolicy.isSupported("URGENT"));
        assertThrows(GatewayException.class,
                () -> TicketSlaPolicy.deadline("CRITICAL", LocalDateTime.now()));
        assertThrows(GatewayException.class,
                () -> TicketSlaPolicy.deadline(null, LocalDateTime.now()));
    }
}

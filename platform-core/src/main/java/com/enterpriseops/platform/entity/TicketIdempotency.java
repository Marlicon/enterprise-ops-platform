package com.enterpriseops.platform.entity;

import java.time.LocalDateTime;

/**
 * 工单创建幂等记录：同一操作者 + 同一 Idempotency-Key 只对应一张工单。
 */
public class TicketIdempotency {

    private Long actorId;
    private String idempotencyKey;
    private String requestHash;
    private Long ticketId;
    private LocalDateTime createdAt;

    public Long getActorId() { return actorId; }
    public void setActorId(Long actorId) { this.actorId = actorId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
    public String getRequestHash() { return requestHash; }
    public void setRequestHash(String requestHash) { this.requestHash = requestHash; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}

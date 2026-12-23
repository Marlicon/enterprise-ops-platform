package com.enterpriseops.platform.mapper;

import com.enterpriseops.platform.entity.TicketIdempotency;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface TicketIdempotencyMapper {

    @Select("""
            SELECT actor_id AS actorId, idempotency_key AS idempotencyKey,
                   request_hash AS requestHash, ticket_id AS ticketId, created_at AS createdAt
            FROM ticket_idempotency
            WHERE actor_id = #{actorId} AND idempotency_key = #{idempotencyKey}
            """)
    TicketIdempotency find(@Param("actorId") Long actorId,
                           @Param("idempotencyKey") String idempotencyKey);

    /**
     * 用数据库唯一键抢占幂等键；重复请求返回 0，不抛异常，让外层事务回滚本次新插入的工单。
     */
    @Insert("""
            INSERT IGNORE INTO ticket_idempotency
                (actor_id, idempotency_key, request_hash, ticket_id)
            VALUES
                (#{actorId}, #{idempotencyKey}, #{requestHash}, #{ticketId})
            """)
    int insertIgnore(@Param("actorId") Long actorId,
                     @Param("idempotencyKey") String idempotencyKey,
                     @Param("requestHash") String requestHash,
                     @Param("ticketId") Long ticketId);
}

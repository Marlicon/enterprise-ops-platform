package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.dto.CreateTicketRequest;
import com.enterpriseops.platform.entity.ServiceTicket;
import com.enterpriseops.platform.entity.TicketIdempotency;
import com.enterpriseops.platform.mapper.TicketIdempotencyMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Supplier;

/**
 * 工单创建幂等：按「操作者 + Idempotency-Key」落库，同一键重复请求返回原工单。
 *
 * <p>幂等记录和工单插入在同一事务中：并发请求只有一个能把幂等键写进去，
 * 竞争失败者抛出冲突并回滚刚插入的工单，避免重复建单。</p>
 */
@Service
public class TicketIdempotencyService {

    private static final int MAX_KEY_LENGTH = 128;

    private final TicketIdempotencyMapper mapper;
    private final ServiceTicketService ticketService;

    public TicketIdempotencyService(TicketIdempotencyMapper mapper,
                                    ServiceTicketService ticketService) {
        this.mapper = mapper;
        this.ticketService = ticketService;
    }

    @Transactional
    public ServiceTicket createIdempotent(Long actorId, String idempotencyKey,
                                          String fingerprint, Supplier<ServiceTicket> createAction) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return createAction.get();
        }
        String key = idempotencyKey.trim();
        if (key.length() > MAX_KEY_LENGTH) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "Idempotency-Key must be at most " + MAX_KEY_LENGTH + " characters");
        }
        TicketIdempotency existing = mapper.find(actorId, key);
        if (existing != null) {
            if (!fingerprint.equals(existing.getRequestHash())) {
                throw new GatewayException(ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency-Key was already used with different parameters");
            }
            return ticketService.findById(existing.getTicketId());
        }
        ServiceTicket ticket = createAction.get();
        if (mapper.insertIgnore(actorId, key, fingerprint, ticket.getId()) != 1) {
            // 同参数并发抢占失败：本次新插入的工单随事务回滚；返回可重试的“处理中”，
            // 客户端按同 key 重试会走 existing 分支拿到已提交的那张工单（不再误报参数冲突）。
            throw new GatewayException(ErrorCode.IDEMPOTENCY_IN_PROGRESS,
                    "the same Idempotency-Key is already being processed; retry later");
        }
        return ticket;
    }

    public static String fingerprint(Long enterpriseId, CreateTicketRequest request) {
        String canonical = String.valueOf(enterpriseId)
                + "|" + request.contractId()
                + "|" + request.title()
                + "|" + request.description()
                + "|" + request.category()
                + "|" + request.priority();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }
}

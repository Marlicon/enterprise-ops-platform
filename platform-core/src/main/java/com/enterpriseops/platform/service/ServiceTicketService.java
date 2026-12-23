package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.entity.ServiceTicket;
import com.enterpriseops.platform.mapper.ServiceTicketMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class ServiceTicketService {

    private final ServiceTicketMapper mapper;
    private final com.enterpriseops.platform.mapper.ServiceContractMapper contractMapper;

    public ServiceTicketService(ServiceTicketMapper mapper,
                                com.enterpriseops.platform.mapper.ServiceContractMapper contractMapper) {
        this.mapper = mapper;
        this.contractMapper = contractMapper;
    }

    public PageResult<ServiceTicket> find(Long enterpriseId, String status, Long assigneeId,
                                          int page, int pageSize) {
        int offset = (page - 1) * pageSize;
        return new PageResult<>(mapper.find(enterpriseId, status, assigneeId, pageSize, offset),
                mapper.count(enterpriseId, status, assigneeId), page, pageSize);
    }

    public PageResult<ServiceTicket> find(Long enterpriseId, String status, Long assigneeId,
                                          Long contractId, int page, int pageSize) {
        if (contractId == null) {
            return find(enterpriseId, status, assigneeId, page, pageSize);
        }
        int offset = (page - 1) * pageSize;
        return new PageResult<>(mapper.findByContract(enterpriseId, status, assigneeId, contractId,
                pageSize, offset),
                mapper.countByContract(enterpriseId, status, assigneeId, contractId), page, pageSize);
    }

    public ServiceTicket findById(Long id) {
        ServiceTicket ticket = mapper.findById(id);
        if (ticket == null) {
            throw new GatewayException(ErrorCode.BUSINESS_RESOURCE_NOT_FOUND,
                    "service ticket not found: " + id);
        }
        return ticket;
    }

    @Transactional
    public ServiceTicket transition(Long id, String targetStatus) {
        ServiceTicket ticket = findById(id);
        String currentStatus = ticket.getStatus();
        if (!ServiceTicketStatus.canTransition(currentStatus, targetStatus)) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "invalid ticket transition: " + currentStatus + " -> " + targetStatus);
        }
        int updated = ticket.getVersion() == null
                ? mapper.transition(id, currentStatus, targetStatus)
                : mapper.transitionCas(id, currentStatus, targetStatus, ticket.getVersion());
        if (updated != 1) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "ticket transition failed because its status changed");
        }
        ticket.setStatus(targetStatus);
        return ticket;
    }

    @Transactional
    public ServiceTicket create(Long enterpriseId, Long contractId, String title, String description,
                                String category, String priority, Long createdBy) {
        if (!TicketSlaPolicy.isSupported(priority)) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "unsupported ticket priority: " + priority);
        }
        if (contractId != null && contractMapper != null) {
            com.enterpriseops.platform.entity.ServiceContract contract = contractMapper.findById(contractId);
            if (contract == null) {
                throw new GatewayException(ErrorCode.BUSINESS_RESOURCE_NOT_FOUND,
                        "service contract not found: " + contractId);
            }
            if (!contract.getEnterpriseId().equals(enterpriseId)) {
                throw new GatewayException(ErrorCode.ACCESS_DENIED,
                        "contract does not belong to the requested enterprise");
            }
        }
        java.time.LocalDateTime createdAt = java.time.LocalDateTime.now();
        ServiceTicket ticket = new ServiceTicket();
        ticket.setTicketNo("TK-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        ticket.setEnterpriseId(enterpriseId);
        ticket.setContractId(contractId);
        ticket.setCreatedBy(createdBy);
        ticket.setCategory(category);
        ticket.setPriority(priority);
        ticket.setTitle(title);
        ticket.setDescription(description);
        ticket.setStatus("OPEN");
        ticket.setSlaDeadline(TicketSlaPolicy.deadline(priority, createdAt));
        if (mapper.insert(ticket) != 1) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR,
                    "service ticket insert did not affect exactly one row");
        }
        return ticket;
    }

    @Transactional
    public void rate(Long id, int score, String comment) {
        ServiceTicket ticket = findById(id);
        if (!ServiceTicketStatus.CLOSED.name().equals(ticket.getStatus())) {
            throw new GatewayException(ErrorCode.TICKET_NOT_CLOSED,
                    "only closed tickets can receive satisfaction");
        }
        if (score < 1 || score > 5) {
            throw new GatewayException(ErrorCode.SATISFACTION_SCORE_INVALID,
                    "satisfaction score must be between 1 and 5");
        }
        if (mapper.countSatisfaction(id) > 0) {
            throw new GatewayException(ErrorCode.TICKET_ALREADY_RATED,
                    "ticket satisfaction has already been submitted");
        }
        mapper.insertSatisfaction(id, score, comment);
    }

}

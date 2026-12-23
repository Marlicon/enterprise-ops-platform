package com.enterpriseops.platform.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Update;
import com.enterpriseops.platform.entity.ServiceTicket;

import java.util.List;

@Mapper
public interface ServiceTicketMapper {

    @Select("""
            <script>
            SELECT id, ticket_no, enterprise_id, contract_id, created_by, assignee_id, category, priority,
                   title, description, status, version, sla_deadline, resolved_at, created_at, updated_at,
                   EXISTS(SELECT 1 FROM ticket_satisfaction s WHERE s.ticket_id = service_ticket.id) AS satisfied,
                   (SELECT s.score FROM ticket_satisfaction s WHERE s.ticket_id = service_ticket.id) AS satisfaction_score
            FROM service_ticket
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="assigneeId != null">AND assignee_id = #{assigneeId}</if>
            </where>
            ORDER BY id DESC
            LIMIT #{pageSize} OFFSET #{offset}
            </script>
            """)
    List<ServiceTicket> find(Long enterpriseId, String status, Long assigneeId,
                             int pageSize, int offset);

    @Select("""
            <script>
            SELECT id, ticket_no, enterprise_id, contract_id, created_by, assignee_id, category, priority,
                   title, description, status, version, sla_deadline, resolved_at, created_at, updated_at,
                   EXISTS(SELECT 1 FROM ticket_satisfaction s WHERE s.ticket_id = service_ticket.id) AS satisfied,
                   (SELECT s.score FROM ticket_satisfaction s WHERE s.ticket_id = service_ticket.id) AS satisfaction_score
            FROM service_ticket
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="assigneeId != null">AND assignee_id = #{assigneeId}</if>
                AND contract_id = #{contractId}
            </where>
            ORDER BY id DESC
            LIMIT #{pageSize} OFFSET #{offset}
            </script>
            """)
    List<ServiceTicket> findByContract(Long enterpriseId, String status, Long assigneeId,
                                       Long contractId, int pageSize, int offset);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM service_ticket
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="assigneeId != null">AND assignee_id = #{assigneeId}</if>
            </where>
            </script>
            """)
    long count(Long enterpriseId, String status, Long assigneeId);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM service_ticket
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="assigneeId != null">AND assignee_id = #{assigneeId}</if>
                AND contract_id = #{contractId}
            </where>
            </script>
            """)
    long countByContract(Long enterpriseId, String status, Long assigneeId, Long contractId);

    @Select("""
            SELECT id, ticket_no, enterprise_id, contract_id, created_by, assignee_id, category, priority,
                   title, description, status, version, sla_deadline, resolved_at, created_at, updated_at,
                   EXISTS(SELECT 1 FROM ticket_satisfaction s WHERE s.ticket_id = service_ticket.id) AS satisfied,
                   (SELECT s.score FROM ticket_satisfaction s WHERE s.ticket_id = service_ticket.id) AS satisfaction_score
            FROM service_ticket
            WHERE id = #{id}
            """)
    ServiceTicket findById(Long id);

    /** SLA 扫描：未关闭且截止时间早于阈值的工单（临期/超期），按截止时间升序。 */
    @Select("""
            SELECT id, ticket_no, enterprise_id, contract_id, created_by, assignee_id, category, priority,
                   title, description, status, version, sla_deadline, resolved_at, created_at, updated_at,
                   EXISTS(SELECT 1 FROM ticket_satisfaction s WHERE s.ticket_id = service_ticket.id) AS satisfied,
                   (SELECT s.score FROM ticket_satisfaction s WHERE s.ticket_id = service_ticket.id) AS satisfaction_score
            FROM service_ticket
            WHERE status NOT IN ('RESOLVED', 'CLOSED') AND sla_deadline <= #{threshold}
            ORDER BY sla_deadline ASC
            LIMIT #{limit}
            """)
    List<ServiceTicket> findSlaDue(java.time.LocalDateTime threshold, int limit);

    @Update("""
            UPDATE service_ticket
            SET status = #{targetStatus}, version = version + 1,
                resolved_at = CASE WHEN #{targetStatus} = 'RESOLVED' THEN CURRENT_TIMESTAMP ELSE resolved_at END
            WHERE id = #{id} AND status = #{currentStatus} AND version = #{expectedVersion}
            """)
    int transitionCas(Long id, String currentStatus, String targetStatus, Integer expectedVersion);

    /** 兼容旧调用方：不校验版本。新代码应使用 {@link #transitionCas}。 */
    @Update("""
            UPDATE service_ticket
            SET status = #{targetStatus}, version = version + 1,
                resolved_at = CASE WHEN #{targetStatus} = 'RESOLVED' THEN CURRENT_TIMESTAMP ELSE resolved_at END
            WHERE id = #{id} AND status = #{currentStatus}
            """)
    int transition(Long id, String currentStatus, String targetStatus);

    @Insert("""
            INSERT INTO service_ticket
                (ticket_no, enterprise_id, contract_id, created_by, category, priority,
                 title, description, status, sla_deadline)
            VALUES
                (#{ticketNo}, #{enterpriseId}, #{contractId}, #{createdBy}, #{category}, #{priority},
                 #{title}, #{description}, #{status}, #{slaDeadline})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ServiceTicket ticket);

    @Insert("""
            INSERT INTO ticket_satisfaction (ticket_id, score, comment)
            VALUES (#{ticketId}, #{score}, #{comment})
            """)
    int insertSatisfaction(Long ticketId, int score, String comment);

    @Select("""
            SELECT COUNT(*) FROM ticket_satisfaction WHERE ticket_id = #{ticketId}
            """)
    int countSatisfaction(Long ticketId);
}

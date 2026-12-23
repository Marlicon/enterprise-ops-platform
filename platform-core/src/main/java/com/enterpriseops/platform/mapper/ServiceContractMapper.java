package com.enterpriseops.platform.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;
import com.enterpriseops.platform.entity.ServiceContract;

import java.util.List;

@Mapper
public interface ServiceContractMapper {

    @Select("""
            <script>
            SELECT id, contract_no, order_id, enterprise_id, start_date, end_date, amount, status
            FROM service_contract
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="orderId != null">AND order_id = #{orderId}</if>
            </where>
            ORDER BY id DESC
            LIMIT #{pageSize} OFFSET #{offset}
            </script>
            """)
    List<ServiceContract> find(Long enterpriseId, String status, Long orderId,
                               int pageSize, int offset);

    /** 合同到期扫描：ACTIVE 且到期日早于阈值的合同，按到期日升序。 */
    @Select("""
            SELECT id, contract_no, order_id, enterprise_id, start_date, end_date, amount, status
            FROM service_contract
            WHERE status = 'ACTIVE' AND end_date <= #{threshold}
            ORDER BY end_date ASC
            LIMIT #{limit}
            """)
    List<ServiceContract> findExpiring(java.time.LocalDate threshold, int limit);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM service_contract
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="orderId != null">AND order_id = #{orderId}</if>
            </where>
            </script>
            """)
    long count(Long enterpriseId, String status, Long orderId);

    @Select("""
            SELECT id, contract_no, order_id, enterprise_id, start_date, end_date, amount, status
            FROM service_contract
            WHERE id = #{id}
            """)
    ServiceContract findById(Long id);

    @Select("""
            SELECT id, contract_no, order_id, enterprise_id, start_date, end_date, amount, status
            FROM service_contract
            WHERE contract_no = #{contractNo}
            """)
    ServiceContract findByContractNo(@org.apache.ibatis.annotations.Param("contractNo") String contractNo);

    @Insert("""
            INSERT INTO service_contract
                (contract_no, order_id, enterprise_id, start_date, end_date, amount, status)
            VALUES
                (#{contractNo}, #{orderId}, #{enterpriseId}, #{startDate}, #{endDate},
                 #{amount}, #{status})
            """)
    int insert(ServiceContract contract);
}

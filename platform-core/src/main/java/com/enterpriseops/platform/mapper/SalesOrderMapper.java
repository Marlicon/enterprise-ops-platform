package com.enterpriseops.platform.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Update;
import com.enterpriseops.platform.entity.SalesOrder;

import java.util.List;

@Mapper
public interface SalesOrderMapper {

    @Select("""
            <script>
            SELECT id, order_no, enterprise_id, product_id, manager_id, campaign_id,
                   quantity, total_amount, status, version, ordered_at, updated_at
            FROM sales_order
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="managerId != null">AND manager_id = #{managerId}</if>
            </where>
            ORDER BY id DESC
            LIMIT #{pageSize} OFFSET #{offset}
            </script>
            """)
    List<SalesOrder> find(Long enterpriseId, String status, Long managerId,
                          int pageSize, int offset);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM sales_order
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="managerId != null">AND manager_id = #{managerId}</if>
            </where>
            </script>
            """)
    long count(Long enterpriseId, String status, Long managerId);

    @Select("""
            SELECT id, order_no, enterprise_id, product_id, manager_id, campaign_id,
                   quantity, total_amount, status, version, ordered_at, updated_at
            FROM sales_order
            WHERE id = #{id}
            """)
    SalesOrder findById(Long id);

    /** 游标分页：有序主键 + LIMIT，规避深页 OFFSET 的线性扫描。 */
    @Select("""
            SELECT id, order_no, enterprise_id, product_id, manager_id, campaign_id,
                   quantity, total_amount, status, version, ordered_at, updated_at
            FROM sales_order
            WHERE id > #{afterId}
            ORDER BY id
            LIMIT #{limit}
            """)
    List<SalesOrder> findCursor(Long afterId, int limit);

    @Update("""
            UPDATE sales_order
            SET status = #{status}, version = version + 1
            WHERE id = #{id} AND status = 'PENDING_APPROVAL' AND version = #{expectedVersion}
            """)
    int updatePendingStatusCas(Long id, String status, Integer expectedVersion);

    /** 兼容旧调用方：不校验版本，仅按状态 CAS。新代码应使用 {@link #updatePendingStatusCas}。 */
    @Update("""
            UPDATE sales_order
            SET status = #{status}, version = version + 1
            WHERE id = #{id} AND status = 'PENDING_APPROVAL'
            """)
    int updatePendingStatus(Long id, String status);

    @Insert("""
            INSERT INTO sales_order
                (order_no, enterprise_id, product_id, manager_id, campaign_id,
                 quantity, total_amount, status)
            VALUES
                (#{orderNo}, #{enterpriseId}, #{productId}, #{managerId}, #{campaignId},
                 #{quantity}, #{totalAmount}, #{status})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(SalesOrder order);
}

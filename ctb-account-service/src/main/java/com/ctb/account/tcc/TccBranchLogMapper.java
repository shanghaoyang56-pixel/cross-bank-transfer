package com.ctb.account.tcc;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface TccBranchLogMapper extends BaseMapper<TccBranchLog> {

    /**
     * 加行锁读取分支记录：同一分支的 Confirm/Cancel 重试、以及迟到的 Try，在这里串行化。
     */
    @Select("SELECT * FROM tcc_branch_log WHERE xid = #{xid} AND branch_id = #{branchId} FOR UPDATE")
    TccBranchLog selectForUpdate(@Param("xid") String xid, @Param("branchId") long branchId);

    @Select("SELECT * FROM tcc_branch_log WHERE xid = #{xid} AND branch_id = #{branchId}")
    TccBranchLog selectByBranch(@Param("xid") String xid, @Param("branchId") long branchId);

    @Update("UPDATE tcc_branch_log SET status = #{status} WHERE id = #{id}")
    int updateStatus(@Param("id") Long id, @Param("status") TccStatus status);

    /** 删除超过保留期的已结束分支记录（按数据库时间计算），每次最多 limit 条 */
    @Delete("""
            DELETE FROM tcc_branch_log
             WHERE status IN ('CONFIRMED', 'CANCELLED')
               AND updated_at < NOW(3) - INTERVAL #{days} DAY
             LIMIT #{limit}
            """)
    int deleteFinishedBefore(@Param("days") int days, @Param("limit") int limit);
}

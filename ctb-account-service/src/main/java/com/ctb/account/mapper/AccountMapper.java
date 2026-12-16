package com.ctb.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ctb.account.domain.Account;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

@Mapper
public interface AccountMapper extends BaseMapper<Account> {

    /**
     * 原子入账（增加余额）。
     *
     * @return 影响行数；0 表示账户状态不是 ACTIVE
     */
    @Update("""
            UPDATE account
               SET balance = balance + #{amount}, version = version + 1
             WHERE id = #{id} AND status = 'ACTIVE'
            """)
    int credit(@Param("id") Long id, @Param("amount") BigDecimal amount);

    /**
     * 原子扣款（减少余额）。
     * <p>
     * “检查可用余额”和“扣减”在同一条 UPDATE 里完成，由 InnoDB 行锁保证原子性：
     * 并发扣款时后到的语句会等待行锁，拿到锁后基于最新余额重新判断 WHERE 条件，
     * 因此不会出现“两个请求都读到余额充足、都扣成功”导致超扣的问题。
     *
     * @return 影响行数；0 表示可用余额不足或账户状态不是 ACTIVE
     */
    @Update("""
            UPDATE account
               SET balance = balance - #{amount}, version = version + 1
             WHERE id = #{id} AND status = 'ACTIVE' AND balance - frozen_amount >= #{amount}
            """)
    int debit(@Param("id") Long id, @Param("amount") BigDecimal amount);

    /** 分户账余额合计，用于总分核对 */
    @Select("SELECT COALESCE(SUM(balance), 0) FROM account")
    BigDecimal sumBalance();
}

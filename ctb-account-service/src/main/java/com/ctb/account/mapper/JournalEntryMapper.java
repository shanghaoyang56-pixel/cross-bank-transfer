package com.ctb.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ctb.account.api.dto.TrialBalanceDTO;
import com.ctb.account.domain.JournalEntry;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface JournalEntryMapper extends BaseMapper<JournalEntry> {

    /** 按科目汇总借、贷方发生额（包含没有发生额的科目） */
    @Select("""
            SELECT g.gl_code AS glCode,
                   g.gl_name AS glName,
                   COALESCE(SUM(CASE WHEN j.direction = 'D' THEN j.amount END), 0) AS debit,
                   COALESCE(SUM(CASE WHEN j.direction = 'C' THEN j.amount END), 0) AS credit
              FROM gl_account g
              LEFT JOIN journal_entry j ON j.gl_code = g.gl_code
             GROUP BY g.gl_code, g.gl_name
             ORDER BY g.gl_code
            """)
    List<TrialBalanceDTO.Line> trialBalanceLines();
}

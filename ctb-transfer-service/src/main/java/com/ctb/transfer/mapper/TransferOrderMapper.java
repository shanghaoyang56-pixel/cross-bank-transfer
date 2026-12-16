package com.ctb.transfer.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ctb.transfer.domain.TransferOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;

@Mapper
public interface TransferOrderMapper extends BaseMapper<TransferOrder> {

    /** 数据库当前日期：对账日期口径与 finished_at（数据库 NOW）保持一致 */
    @Select("SELECT CURDATE()")
    LocalDate dbToday();
}

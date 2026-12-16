package com.ctb.account.api;

import com.ctb.account.api.dto.AccountDTO;
import com.ctb.account.api.dto.BankInfoDTO;
import com.ctb.account.api.dto.ClearingStatementDTO;
import com.ctb.account.api.dto.InternalCheckDTO;
import com.ctb.account.api.dto.TccTransferRequest;
import com.ctb.account.api.dto.TransferLegDTO;
import com.ctb.common.api.Result;

import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 账户服务对外（服务间）契约。
 * <p>
 * 账户服务的 Controller 实现该接口；转账服务为每家银行声明一个继承该接口的 FeignClient。
 * 这样接口路径、参数只定义一次，两边不会不一致。
 * <p>
 * 只放其他服务需要调用的接口。开户、存取款等银行内部操作不在这里。
 * <p>
 * TCC 只有 Try 走 HTTP：由转账服务在全局事务中调用，XID 通过请求头透传。
 * Confirm / Cancel 由 Seata TC 通过 RPC 直接回调账户服务，不经过这里。
 */
public interface AccountApi {

    @GetMapping("/api/bank/info")
    Result<BankInfoDTO> info();

    /** 查询账户。转账前用于校验收款账户是否存在、户名是否一致。 */
    @GetMapping("/api/accounts/{accountNo}")
    Result<AccountDTO> getAccount(@PathVariable("accountNo") String accountNo);

    /** TCC Try（付款行）：冻结付款账户资金 */
    @PostMapping("/api/tcc/transfer-out/try")
    Result<Void> tryTransferOut(@RequestBody TccTransferRequest request);

    /** TCC Try（收款行）：校验收款账户并登记待入账 */
    @PostMapping("/api/tcc/transfer-in/try")
    Result<Void> tryTransferIn(@RequestBody TccTransferRequest request);

    /**
     * 查询某笔转账在本行的处理状态。转账服务核实“处理中”的转账单时使用：
     * 两家银行的流水才是资金是否真正变动的事实依据。
     *
     * @param direction D 查转出（付款行），C 查转入（收款行）
     */
    @GetMapping("/api/tcc/transfers/{transferNo}")
    Result<TransferLegDTO> queryTransferLeg(@PathVariable("transferNo") String transferNo,
                                            @RequestParam("direction") String direction);

    /** 银行内部日终检查：流水、分录、余额、冻结金额相互核对 */
    @GetMapping("/api/recon/internal-check")
    Result<InternalCheckDTO> internalCheck();

    /** 某日的跨行清算对账单（按入账时间划分日期） */
    @GetMapping("/api/recon/clearing-statement")
    Result<ClearingStatementDTO> clearingStatement(
            @RequestParam("date") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date);
}

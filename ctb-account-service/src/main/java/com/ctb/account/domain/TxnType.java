package com.ctb.account.domain;

/**
 * 交易类型及其记账规则。
 * <p>
 * 每种交易对应固定的借、贷科目（类似 Fineract 中产品配置的会计规则），保证每笔入账一借一贷、借贷相等：
 * <pre>
 * 存款        借 1001 库存现金       贷 2011 吸收存款
 * 取款        借 2011 吸收存款       贷 1001 库存现金
 * 跨行转出    借 2011 吸收存款       贷 3001 清算资金往来
 * 跨行转入    借 3001 清算资金往来   贷 2011 吸收存款
 * </pre>
 */
public enum TxnType {

    DEPOSIT(Direction.C, GlCodes.CASH, GlCodes.CUSTOMER_DEPOSIT),
    WITHDRAW(Direction.D, GlCodes.CUSTOMER_DEPOSIT, GlCodes.CASH),
    TRANSFER_OUT(Direction.D, GlCodes.CUSTOMER_DEPOSIT, GlCodes.CLEARING),
    TRANSFER_IN(Direction.C, GlCodes.CLEARING, GlCodes.CUSTOMER_DEPOSIT);

    /** 对客户账户的方向：C 增加余额，D 减少余额 */
    private final Direction accountDirection;
    private final String debitGlCode;
    private final String creditGlCode;

    TxnType(Direction accountDirection, String debitGlCode, String creditGlCode) {
        this.accountDirection = accountDirection;
        this.debitGlCode = debitGlCode;
        this.creditGlCode = creditGlCode;
    }

    public Direction accountDirection() {
        return accountDirection;
    }

    public String debitGlCode() {
        return debitGlCode;
    }

    public String creditGlCode() {
        return creditGlCode;
    }

    public static final class GlCodes {
        public static final String CASH = "1001";
        public static final String CUSTOMER_DEPOSIT = "2011";
        public static final String CLEARING = "3001";

        private GlCodes() {
        }
    }
}

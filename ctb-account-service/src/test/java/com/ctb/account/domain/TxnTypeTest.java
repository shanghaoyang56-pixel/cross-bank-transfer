package com.ctb.account.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TxnTypeTest {

    @Test
    void everyTxnTypeDebitsAndCreditsDifferentAccounts() {
        for (TxnType type : TxnType.values()) {
            assertThat(type.debitGlCode()).as(type.name()).isNotEqualTo(type.creditGlCode());
        }
    }

    /** 客户存款是负债类科目：减少客户余额必须借记 2011，增加客户余额必须贷记 2011 */
    @Test
    void customerDepositSideMatchesAccountDirection() {
        for (TxnType type : TxnType.values()) {
            if (type.accountDirection() == Direction.D) {
                assertThat(type.debitGlCode()).as(type.name()).isEqualTo(TxnType.GlCodes.CUSTOMER_DEPOSIT);
            } else {
                assertThat(type.creditGlCode()).as(type.name()).isEqualTo(TxnType.GlCodes.CUSTOMER_DEPOSIT);
            }
        }
    }
}

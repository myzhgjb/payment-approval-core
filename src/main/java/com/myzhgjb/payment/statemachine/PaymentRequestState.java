package com.myzhgjb.payment.statemachine;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** 付款单状态机：所有流转白名单硬编码，非法流转直接抛异常。 */
public enum PaymentRequestState {
    /** 草稿 */
    DRAFT,
    /** 已提交 */
    SUBMITTED,
    /** 审批中 */
    REVIEWING,
    /** 待放款 */
    APPROVED,
    /** 已驳回 */
    REJECTED,
    /** 已放款 */
    PAID;;

    private static final Map<PaymentRequestState, Set<PaymentRequestState>> ALLOWED = new EnumMap<>(PaymentRequestState.class);
    static {
        ALLOWED.put(DRAFT, EnumSet.of(SUBMITTED, REJECTED));
        ALLOWED.put(SUBMITTED, EnumSet.of(REVIEWING, REJECTED));
        ALLOWED.put(REVIEWING, EnumSet.of(APPROVED, REJECTED));
        ALLOWED.put(APPROVED, EnumSet.of(PAID));
        ALLOWED.put(PAID, EnumSet.noneOf(PaymentRequestState.class));
        ALLOWED.put(REJECTED, EnumSet.noneOf(PaymentRequestState.class));
    }

    public boolean canTransitionTo(PaymentRequestState next) {
        return ALLOWED.getOrDefault(this, Set.of()).contains(next);
    }

    public Set<PaymentRequestState> allowedNext() {
        return ALLOWED.getOrDefault(this, Set.of());
    }

    public boolean isTerminal() {
        return this == PAID || this == REJECTED;
    }

    public PaymentRequestState requireTransitionTo(PaymentRequestState next) {
        if (!canTransitionTo(next)) {
            throw new IllegalStateException(
                    "非法状态流转: " + this + " -> " + next + "，允许的下一个状态: " + allowedNext());
        }
        return next;
    }
}

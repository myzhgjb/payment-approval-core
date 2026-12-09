package com.myzhgjb.payment.domain;

import com.myzhgjb.payment.statemachine.PaymentRequestState;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 付款单聚合根：长任务的完整上下文快照，随检查点一起落盘。 */
public class PaymentRequest {
    public String payNo;
    public String payee;
    public long amountCents;
    public String purpose;
    public int requiredLevels;
    public String state = "DRAFT";
    public List<Map<String, Object>> decisions = new ArrayList<>();
    public String runId;
    public int cpSeq;
    public long createdAtMillis;
    public String createdAt;
    public String updatedAt;
    public String lastError;

    public PaymentRequest() {}

    public static PaymentRequest create(String no, Object[] vals) {
        PaymentRequest e = new PaymentRequest();
        e.payNo = no;
        e.payee = String.valueOf(vals[0]);
        e.amountCents = vals[1] == null ? 0 : ((Number) vals[1]).longValue();
        e.purpose = String.valueOf(vals[2]);
        e.requiredLevels = vals[3] == null ? 0 : ((Number) vals[3]).intValue();
        e.state = "DRAFT";
        e.runId = "RUN-" + no;
        e.createdAtMillis = System.currentTimeMillis();
        e.createdAt = Instant.now().toString();
        e.updatedAt = e.createdAt;
        return e;
    }

    public PaymentRequestState state() { return PaymentRequestState.valueOf(state); }

    public void setState(PaymentRequestState next) {
        this.state = next.name();
        this.updatedAt = Instant.now().toString();
    }

    public void touch() { this.updatedAt = Instant.now().toString(); }

    public Map<String, Object> toView() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("payNo", payNo);
        m.put("payee", payee);
        m.put("amountCents", amountCents);
        m.put("purpose", purpose);
        m.put("requiredLevels", requiredLevels);
        m.put("state", state);
        m.put("decisions", decisions);
        m.put("cpSeq", cpSeq);
        m.put("lastError", lastError);
        m.put("ageSeconds", (System.currentTimeMillis() - createdAtMillis) / 1000);
        m.put("createdAt", createdAt);
        m.put("updatedAt", updatedAt);
        return m;
    }
}

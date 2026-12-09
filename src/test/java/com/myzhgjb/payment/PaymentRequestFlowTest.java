package com.myzhgjb.payment;

import com.myzhgjb.payment.approval.ApprovalJournal;
import com.myzhgjb.payment.audit.AuditService;
import com.myzhgjb.payment.checkpoint.CheckpointStore;
import com.myzhgjb.payment.domain.PaymentRequest;
import com.myzhgjb.payment.engine.PaymentRequestEngine;
import com.myzhgjb.payment.idempotency.IdempotencyService;
import com.myzhgjb.payment.llm.LlmAdvisor;
import com.myzhgjb.payment.statemachine.PaymentRequestState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 纯单元测试（不启动 Spring 上下文），覆盖确定性核心与模型降级。 */
class PaymentRequestFlowTest {

    @TempDir Path tmp;
    private PaymentRequestEngine engine;
    private CheckpointStore cps;
    private AuditService audit;
    private LlmAdvisor advisor;

    @BeforeEach
    void setUp() {
        String dir = tmp.toString();
        cps = new CheckpointStore(dir);
        audit = new AuditService(dir);
        IdempotencyService idem = new IdempotencyService(dir);
        ApprovalJournal journal = new ApprovalJournal(dir);
        advisor = new LlmAdvisor("", "https://api.deepseek.com", "deepseek-flash");
        engine = new PaymentRequestEngine(cps, idem, audit, journal, advisor);
    }

    private PaymentRequest newCase() { return engine.create(new Object[]{"华辰电子", 580000, "设备采购尾款", 3}); }

    @Test void t01_stateMachineAllowsOnlyWhitelistedTransitions() {
        assertTrue(PaymentRequestState.DRAFT.canTransitionTo(PaymentRequestState.SUBMITTED));
        assertFalse(PaymentRequestState.DRAFT.canTransitionTo(PaymentRequestState.PAID));
    }

    @Test void t02_illegalTransitionThrows() {
        assertThrows(IllegalStateException.class,
                () -> PaymentRequestState.DRAFT.requireTransitionTo(PaymentRequestState.PAID));
    }

    @Test void t03_terminalStateHasNoNext() {
        assertTrue(PaymentRequestState.PAID.isTerminal());
        assertTrue(PaymentRequestState.PAID.allowedNext().isEmpty());
    }

    @Test void t04_createWritesCheckpoint() {
        PaymentRequest e = newCase();
        assertEquals(1, cps.count(e.runId));
        assertEquals("DRAFT", e.state);
    }

    @Test void t05_checkpointSequenceIsContinuous() {
        PaymentRequest e = newCase();
        engine.advance(e.payNo, "测试");
        assertEquals(0L, cps.firstGap(e.runId));
        assertEquals(2, cps.count(e.runId));
    }

    @Test void t06_advanceFollowsWhitelist() {
        PaymentRequest e = newCase();
        engine.advance(e.payNo, "测试");
        assertEquals("SUBMITTED", e.state);
        engine.advance(e.payNo, "测试");
        assertEquals("REVIEWING", e.state);
    }

    @Test void t07_cannotApproveBeforeReviewState() {
        PaymentRequest e = newCase();
        assertThrows(IllegalStateException.class,
                () -> engine.approve(e.payNo, "复核员", "同意", true));
    }

    @Test void t08_approvePassMovesToApproved() {
        PaymentRequest e = newCase();
        engine.advance(e.payNo, "测试");
        engine.advance(e.payNo, "测试");
        engine.approve(e.payNo, "复核员", "同意", true);
        assertEquals("APPROVED", e.state);
        assertEquals(1, e.decisions.size());
    }

    @Test void t09_approveRejectIsTerminal() {
        PaymentRequest e = newCase();
        engine.advance(e.payNo, "测试");
        engine.advance(e.payNo, "测试");
        engine.approve(e.payNo, "复核员", "退回", false);
        assertEquals("REJECTED", e.state);
        assertTrue(e.state().isTerminal());
    }

    @Test void t10_executeIsIdempotent() {
        PaymentRequest e = newCase();
        engine.advance(e.payNo, "测试");
        engine.advance(e.payNo, "测试");
        engine.approve(e.payNo, "复核员", "同意", true);
        Map<String, Object> first = engine.execute(e.payNo, false);
        assertFalse((Boolean) first.get("duplicated"));
        Map<String, Object> again = engine.execute(e.payNo, false);
        assertTrue((Boolean) again.get("duplicated"));
    }

    @Test void t11_executeFailureIsRetryable() {
        PaymentRequest e = newCase();
        engine.advance(e.payNo, "测试");
        engine.advance(e.payNo, "测试");
        engine.approve(e.payNo, "复核员", "同意", true);
        assertTrue((Boolean) engine.execute(e.payNo, true).get("failed"));
        assertEquals("APPROVED", e.state);
        assertFalse((Boolean) engine.execute(e.payNo, false).get("duplicated"));
    }

    @Test void t12_crashThenResumeFromCheckpoint() {
        PaymentRequest e = newCase();
        engine.advance(e.payNo, "测试");
        String no = e.payNo;
        String state = e.state;
        engine.simulateCrash(no);
        assertThrows(IllegalArgumentException.class, () -> engine.require(no));
        PaymentRequest back = engine.resume(no);
        assertEquals(state, back.state);
        assertEquals(no, back.payNo);
    }

    @Test void t13_auditRecordsEveryStep() {
        PaymentRequest e = newCase();
        engine.advance(e.payNo, "测试");
        assertTrue(audit.count() >= 2);
        assertFalse(audit.view(e.payNo).isEmpty());
    }

    @Test void t14_llmAdvisorDegradesWithoutKey() {
        assertFalse(advisor.isEnabled());
        Map<String, Object> r = advisor.advise(Map.of("state", "DRAFT"));
        assertEquals("local-fallback", r.get("source"));
        assertTrue(r.get("readonly").equals(true));
        assertTrue(((String) r.get("text")).contains("状态"));
    }

    @Test void t15_dashboardAndSeed() {
        Map<String, Object> seed = engine.seedDemo();
        assertEquals(4, ((Number) seed.get("created")).intValue());
        assertEquals(4, ((Number) engine.dashboard().get("total")).intValue());
    }
}

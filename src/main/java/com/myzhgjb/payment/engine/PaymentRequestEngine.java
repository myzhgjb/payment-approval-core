package com.myzhgjb.payment.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myzhgjb.payment.approval.ApprovalJournal;
import com.myzhgjb.payment.audit.AuditService;
import com.myzhgjb.payment.checkpoint.Checkpoint;
import com.myzhgjb.payment.checkpoint.CheckpointStore;
import com.myzhgjb.payment.domain.PaymentRequest;
import com.myzhgjb.payment.idempotency.IdempotencyService;
import com.myzhgjb.payment.llm.LlmAdvisor;
import com.myzhgjb.payment.statemachine.PaymentRequestState;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 付款审批与放款编排引擎。
 * 确定性部分：状态机白名单、检查点、幂等、审批门禁、审计。
 * 模型只读：LlmAdvisor 仅生成文字建议，不参与任何状态/金额/审批决策。
 */
@Service
public class PaymentRequestEngine {

    private final Map<String, PaymentRequest> cases = new ConcurrentHashMap<>();
    private final CheckpointStore checkpoints;
    private final IdempotencyService idempotency;
    private final AuditService audit;
    private final ApprovalJournal journal;
    private final LlmAdvisor advisor;
    private final ObjectMapper mapper = new ObjectMapper();

    public PaymentRequestEngine(CheckpointStore checkpoints, IdempotencyService idempotency,
                            AuditService audit, ApprovalJournal journal, LlmAdvisor advisor) {
        this.checkpoints = checkpoints;
        this.idempotency = idempotency;
        this.audit = audit;
        this.journal = journal;
        this.advisor = advisor;
    }

    @PostConstruct
    public void recoverUnfinished() {
        for (String runId : checkpoints.listRuns()) {
            Optional<Checkpoint> last = checkpoints.loadLatest(runId);
            if (last.isEmpty()) continue;
            try {
                PaymentRequest e = mapper.readValue(last.get().payload(), PaymentRequest.class);
                if (!e.state().isTerminal()) cases.putIfAbsent(e.payNo, e);
            } catch (Exception ex) {
                System.err.println("[恢复] 检查点解析失败 run=" + runId + " : " + ex.getMessage());
            }
        }
    }

    public synchronized PaymentRequest create(Object[] vals) {
        String no = "PAY" + System.currentTimeMillis() % 10_000_000;
        PaymentRequest e = PaymentRequest.create(no, vals);
        cases.put(no, e);
        checkpoint(e, "create");
        audit.record(no, "create", "系统", "创建付款单", no, 0, "OK");
        return e;
    }

    /** 推进到下一状态：只能按状态机白名单走一步 */
    public synchronized PaymentRequest advance(String no, String actor) {
        PaymentRequest e = require(no);
        PaymentRequestState next = switch (e.state()) {
            case DRAFT -> PaymentRequestState.SUBMITTED;
            case SUBMITTED -> PaymentRequestState.REVIEWING;
            default -> throw new IllegalStateException("当前状态需走审批或执行，不能简单推进: " + e.state);
        };
        transition(e, next, "advance");
        audit.record(no, "advance", actor == null ? "操作员" : actor, "提交付款",
                e.state + " / " + no, 0, "OK");
        return e;
    }

    /** 审批门禁：只有审批态能通过，决策独立落盘 */
    public synchronized Map<String, Object> approve(String no, String actor, String comment, boolean pass) {
        PaymentRequest e = require(no);
        if (e.state() != PaymentRequestState.REVIEWING) {
            throw new IllegalStateException("当前状态不允许审批: " + e.state);
        }
        String op = actor == null || actor.isBlank() ? "复核员" : actor;
        String note = comment == null || comment.isBlank() ? (pass ? "同意" : "退回") : comment;
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("operator", op); d.put("decision", pass ? "APPROVED" : "REJECTED");
        d.put("comment", note); d.put("at", Instant.now().toString());
        e.decisions.add(d);
        journal.append(no, 1, "复核员", op, pass ? "APPROVED" : "REJECTED", note);
        transition(e, pass ? PaymentRequestState.APPROVED : PaymentRequestState.REJECTED, pass ? "approved" : "rejected");
        audit.record(no, "approve", op, pass ? "审批通过" : "审批驳回", note, 0, pass ? "OK" : "REJECTED");
        return Map.of("entity", e.toView(), "approved", pass);
    }

    /** 终态动作：走幂等账本，重复调用不重复执行 */
    public synchronized Map<String, Object> execute(String no, boolean simulateFail) {
        PaymentRequest e = require(no);
        Map<String, Object> view = new LinkedHashMap<>();
        if (e.state().isTerminal() && e.state() == PaymentRequestState.PAID) {
            view.put("entity", e.toView());
            view.put("duplicated", true);
            view.put("message", "已办结，幂等账本返回原结果，未重复执行");
            return view;
        }
        if (e.state() != PaymentRequestState.APPROVED) {
            throw new IllegalStateException("尚未审批通过，不能放款。当前状态: " + e.state);
        }
        if (simulateFail) {
            e.lastError = "外部通道超时（模拟）";
            e.touch();
            checkpoint(e, "execute-fail");
            audit.record(no, "execute", "外部通道", "放款失败", e.lastError, 1200, "FAIL");
            view.put("entity", e.toView());
            view.put("failed", true);
            view.put("message", "放款失败：" + e.lastError + "，可重试（幂等键不变）");
            return view;
        }
        String bizKey = no + ":EXEC";
        String key = idempotency.key(bizKey, String.valueOf(e.hashCode()));
        idempotency.execute(key, bizKey, () -> "OK", s -> s, s -> s);
        transition(e, PaymentRequestState.PAID, "executed");
        e.lastError = null;
        audit.record(no, "execute", "系统", "放款成功", "幂等键 " + bizKey, 860, "OK");
        view.put("entity", e.toView());
        view.put("duplicated", false);
        view.put("message", "放款成功");
        return view;
    }

    /** DeepSeek 只读顾问：失败/未配置自动降级，绝不影响确定性流程 */
    public Map<String, Object> advise(String no) {
        PaymentRequest e = require(no);
        return advisor.advise(e.toView());
    }

    public Map<String, Object> detail(String no) {
        PaymentRequest e = require(no);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("entity", e.toView());
        List<Map<String, Object>> cps = new ArrayList<>();
        for (Checkpoint cp : checkpoints.loadAll("RUN-" + no)) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("seq", cp.seq()); x.put("step", cp.step());
            x.put("state", cp.state()); x.put("createdAt", cp.createdAt());
            cps.add(x);
        }
        m.put("checkpoints", cps);
        m.put("journal", journal.view(no));
        m.put("audit", audit.view(no));
        return m;
    }

    public Map<String, Object> dashboard() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", cases.size());
        m.put("draft", cases.values().stream().filter(e -> e.state.equals("DRAFT")).count());
        m.put("submitted", cases.values().stream().filter(e -> e.state.equals("SUBMITTED")).count());
        m.put("reviewing", cases.values().stream().filter(e -> e.state.equals("REVIEWING")).count());
        m.put("approved", cases.values().stream().filter(e -> e.state.equals("APPROVED")).count());
        m.put("rejected", cases.values().stream().filter(e -> e.state.equals("REJECTED")).count());
        m.put("paid", cases.values().stream().filter(e -> e.state.equals("PAID")).count());
        m.put("auditEvents", audit.count());
        m.put("checkpointRuns", checkpoints.listRuns().size());
        m.put("idempotencyEntries", idempotency.size());
        m.put("llmEnabled", advisor.isEnabled());
        return m;
    }

    public List<Map<String, Object>> listViews() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (PaymentRequest e : cases.values().stream()
                .sorted((a, b) -> Long.compare(b.createdAtMillis, a.createdAtMillis)).toList()) {
            list.add(e.toView());
        }
        return list;
    }

    public synchronized Map<String, Object> simulateCrash(String no) {
        PaymentRequest e = require(no);
        int n = checkpoints.count(e.runId);
        cases.remove(no);
        audit.record(no, "crash", "演练", "模拟强杀进程",
                "内存上下文已丢弃，磁盘检查点保留 " + n + " 条", 0, "CRASH");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("crashed", true);
        m.put("checkpointCount", n);
        m.put("stateBeforeCrash", e.state);
        return m;
    }

    public synchronized PaymentRequest resume(String no) {
        Optional<Checkpoint> last = checkpoints.loadLatest("RUN-" + no);
        if (last.isEmpty()) throw new IllegalStateException("没有可恢复的检查点: " + no);
        try {
            PaymentRequest e = mapper.readValue(last.get().payload(), PaymentRequest.class);
            cases.put(e.payNo, e);
            audit.record(no, "resume", "系统", "从检查点恢复",
                    "恢复到第 " + e.cpSeq + " 帧 / 状态 " + e.state, 0, "OK");
            return e;
        } catch (Exception ex) {
            throw new IllegalStateException("检查点反序列化失败: " + no, ex);
        }
    }

    public synchronized Map<String, Object> seedDemo() {
                java.util.List<Map<String, Object>> created = new ArrayList<>();
        PaymentRequest c0 = create(new Object[]{"华辰电子", 580000, "设备采购尾款", 3});
        created.add(c0.toView());
        PaymentRequest c1 = create(new Object[]{"远东精密", 12600, "办公耗材", 1});
        advance(c1.payNo, "演示");
        created.add(c1.toView());
        PaymentRequest c2 = create(new Object[]{"恒立机电", 238000, "年度维保", 2});
        advance(c2.payNo, "演示");
        advance(c2.payNo, "演示");
        created.add(c2.toView());
        PaymentRequest c3 = create(new Object[]{"中拓材料", 4200, "样品费", 1});
        advance(c3.payNo, "演示");
        advance(c3.payNo, "演示");
        approve(c3.payNo, "复核员", "演示通过", true);
        created.add(c3.toView());
        return Map.of("created", created.size(), "entities", created);
    }

    public synchronized void resetAll() {
        cases.clear();
        for (String r : checkpoints.listRuns()) checkpoints.clear(r);
        journal.clear();
        audit.reset();
    }

    public PaymentRequest require(String no) {
        PaymentRequest e = cases.get(no);
        if (e == null) throw new IllegalArgumentException("付款单不存在: " + no);
        return e;
    }

    private void transition(PaymentRequest e, PaymentRequestState next, String step) {
        e.state().requireTransitionTo(next);
        e.setState(next);
        checkpoint(e, step);
    }

    private void checkpoint(PaymentRequest e, String step) {
        long seq = checkpoints.count(e.runId) + 1;
        e.cpSeq = (int) seq;
        e.touch();
        checkpoints.append(e.runId, seq, step, e.state, e);
    }
}

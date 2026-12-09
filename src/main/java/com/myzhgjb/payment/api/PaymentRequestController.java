package com.myzhgjb.payment.api;

import com.myzhgjb.payment.engine.PaymentRequestEngine;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 付款审批与放款工作台接口。 */
@RestController
@RequestMapping("/api")
public class PaymentRequestController {

    private final PaymentRequestEngine engine;

    public PaymentRequestController(PaymentRequestEngine engine) { this.engine = engine; }

    @GetMapping("/dashboard") public Map<String, Object> dashboard() { return engine.dashboard(); }

    @GetMapping("/entities") public List<Map<String, Object>> list() { return engine.listViews(); }

    @GetMapping("/entities/{no}") public Map<String, Object> detail(@PathVariable String no) {
        return engine.detail(no);
    }

    @PostMapping("/entities") public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> req) {
        Map<String, Object> r = req == null ? Map.of() : req;
        Object[] vals = new Object[]{
            r.get("payee") == null ? "默认付款单" : r.get("payee").toString(),
            r.get("amountCents") instanceof Number numamountCents ? numamountCents.longValue() : 0,
            r.get("purpose") == null ? "默认付款单" : r.get("purpose").toString(),
            r.get("requiredLevels") instanceof Number numrequiredLevels ? numrequiredLevels.intValue() : 0
        };
        return Map.of("entity", engine.create(vals).toView());
    }

    @PostMapping("/entities/{no}/advance") public Map<String, Object> advance(
            @PathVariable String no, @RequestParam(required = false) String actor) {
        return Map.of("entity", engine.advance(no, actor).toView());
    }

    public record Decision(String actor, String comment, Boolean pass) {}

    @PostMapping("/entities/{no}/approve") public Map<String, Object> approve(
            @PathVariable String no, @RequestBody(required = false) Decision req) {
        Decision r = req == null ? new Decision(null, null, true) : req;
        return engine.approve(no, r.actor(), r.comment(), r.pass() == null || r.pass());
    }

    @PostMapping("/entities/{no}/execute") public Map<String, Object> execute(
            @PathVariable String no, @RequestParam(defaultValue = "false") boolean fail) {
        return engine.execute(no, fail);
    }

    @GetMapping("/entities/{no}/advise") public Map<String, Object> advise(@PathVariable String no) {
        return engine.advise(no);
    }

    @PostMapping("/entities/{no}/crash") public Map<String, Object> crash(@PathVariable String no) {
        return engine.simulateCrash(no);
    }

    @PostMapping("/entities/{no}/resume") public Map<String, Object> resume(@PathVariable String no) {
        return Map.of("entity", engine.resume(no).toView());
    }

    @PostMapping("/seed") public Map<String, Object> seed() { return engine.seedDemo(); }

    @PostMapping("/reset") public Map<String, Object> reset() {
        engine.resetAll();
        return Map.of("ok", true, "message", "演示数据已重置");
    }

    @ExceptionHandler
    public ResponseEntity<Map<String, Object>> handle(Exception e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.getClass().getSimpleName());
        body.put("message", e.getMessage());
        return ResponseEntity.badRequest().body(body);
    }
}

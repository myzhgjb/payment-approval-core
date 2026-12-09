package com.myzhgjb.payment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 付款审批与放款 服务入口。 */
@EnableScheduling
@SpringBootApplication
public class PaymentApprovalApplication {
    public static void main(String[] args) {
        SpringApplication.run(PaymentApprovalApplication.class, args);
    }
}

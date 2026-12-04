package com.amauta.amauta_backend.service;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@ConditionalOnProperty(name = "app.checkout.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class CheckoutScheduler {
    private final CheckoutService service;
    public CheckoutScheduler(CheckoutService service) { this.service = service; }
    @Scheduled(fixedDelayString = "${app.checkout.revision-ms:30000}")
    public void revisar() { service.revisarPendientes(); }
}

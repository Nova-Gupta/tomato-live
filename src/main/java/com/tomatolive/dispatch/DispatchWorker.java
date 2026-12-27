package com.tomatolive.dispatch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The async worker. HTTP requests only put jobs on the queue. */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "app.worker-enabled", matchIfMissing = true)
public class DispatchWorker {
    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private final DispatchQueue queue;
    private final DispatchService service;

    public DispatchWorker(DispatchQueue queue, DispatchService service) {
        this.queue = queue;
        this.service = service;
    }

    @Scheduled(fixedDelay = 200)
    void work() {
        for (String orderId : queue.popDue()) {
            try {
                service.dispatch(orderId);
            } catch (RuntimeException e) {
                log.warn("Dispatch failed for order {}, retrying", orderId, e);
                queue.enqueue(orderId, 2000);
            }
        }
    }

    @Scheduled(fixedDelay = 500)
    void expire() { service.expireOffers(); }

    @Scheduled(fixedDelay = 15000)
    void recover() { service.requeueStranded(); }
}

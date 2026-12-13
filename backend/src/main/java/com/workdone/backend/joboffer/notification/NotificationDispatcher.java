package com.workdone.backend.joboffer.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "workdone.discord.dispatcher-enabled", havingValue = "true")
@RequiredArgsConstructor
class NotificationDispatcher {
    private final NotificationOutbox outbox;
    private final DiscordDelivery discord;

    @Scheduled(fixedDelay = 5000)
    @Transactional(propagation = Propagation.NEVER)
    public void dispatch() {
        var lease = outbox.claim();
        if (lease == null) return;
        long deadline = DiscordDelivery.deadline();
        var message = outbox.begin(lease);
        if (message != null) outbox.settle(lease, discord.send(message, deadline, () -> outbox.canSend(lease)));
    }
}

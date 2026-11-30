package com.confereantes.service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Per-user SSE delivery using short-lived, one-use tickets for native EventSource clients. */
@Service
public class CallTriageEvents {

    private record Ticket(String email, Instant expiresAt) {
    }

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Map<String, CopyOnWriteArraySet<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "call-triage-sse-heartbeat");
        thread.setDaemon(true);
        return thread;
    });
    private final SecureRandom random = new SecureRandom();

    public CallTriageEvents() {
        heartbeat.scheduleAtFixedRate(this::sendHeartbeats, 20, 20, TimeUnit.SECONDS);
    }

    public String issueTicket(String email) {
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        tickets.put(token, new Ticket(email, Instant.now().plusSeconds(90)));
        removeExpiredTickets();
        return token;
    }

    public SseEmitter subscribe(String token) {
        Ticket ticket = tickets.remove(token);
        if (ticket == null || ticket.expiresAt().isBefore(Instant.now())) {
            throw new IllegalArgumentException("Ticket SSE ausente, expirado ou já utilizado");
        }

        SseEmitter emitter = new SseEmitter(0L);
        emitters.computeIfAbsent(ticket.email(), ignored -> new CopyOnWriteArraySet<>()).add(emitter);
        emitter.onCompletion(() -> remove(ticket.email(), emitter));
        emitter.onTimeout(() -> {
            emitter.complete();
            remove(ticket.email(), emitter);
        });
        emitter.onError(ignored -> remove(ticket.email(), emitter));
        try {
            emitter.send(SseEmitter.event().name("conectado").data(Map.of("connected", true)));
        } catch (Exception exception) {
            remove(ticket.email(), emitter);
            emitter.completeWithError(exception);
        }
        return emitter;
    }

    public void publish(String email, String eventName, Object payload) {
        var recipients = emitters.get(email);
        if (recipients == null) {
            return;
        }
        for (SseEmitter emitter : recipients) {
            try {
                emitter.send(SseEmitter.event()
                        .name(eventName)
                        .data(payload, MediaType.APPLICATION_JSON));
            } catch (Exception exception) {
                remove(email, emitter);
                emitter.completeWithError(exception);
            }
        }
    }

    private void sendHeartbeats() {
        emitters.forEach((email, recipients) -> recipients.forEach(emitter -> {
            try {
                emitter.send(SseEmitter.event().comment("keepalive"));
            } catch (Exception exception) {
                remove(email, emitter);
                emitter.completeWithError(exception);
            }
        }));
    }

    private void removeExpiredTickets() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
    }

    private void remove(String email, SseEmitter emitter) {
        var recipients = emitters.get(email);
        if (recipients != null) {
            recipients.remove(emitter);
            if (recipients.isEmpty()) {
                emitters.remove(email, recipients);
            }
        }
    }
}

package com.confereantes.service;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import com.confereantes.service.CallRiskResult.Signal;
import com.confereantes.dto.MessageResponse;
import com.confereantes.model.Message;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Receives Twilio's μ-law stream and analyzes short in-memory audio windows. */
@Component
public class TwilioMediaStreamHandler extends TextWebSocketHandler {

    private static final Logger logger = LoggerFactory.getLogger(TwilioMediaStreamHandler.class);

    private static final class StreamState {
        private final String email;
        private final String callSid;
        private final Long alertId;
        private final Map<String, ByteArrayOutputStream> audioByTrack = new HashMap<>();
        private CompletableFuture<Void> pipeline = CompletableFuture.completedFuture(null);
        private boolean closing;

        private StreamState(String email, String callSid, Long alertId) {
            this.email = email;
            this.callSid = callSid;
            this.alertId = alertId;
        }
    }

    private final String streamToken;
    private final String userEmail;
    private final int chunkBytes;
    private final GeminiAiService gemini;
    private final MessageService messageService;
    private final CallTriageEvents events;
    private final ObjectMapper objectMapper;
    private final Executor executor;
    private final Map<String, StreamState> streams = new ConcurrentHashMap<>();

    public TwilioMediaStreamHandler(
            @Value("${triage.stream-token:}") String streamToken,
            @Value("${triage.user-email:}") String userEmail,
            @Value("${triage.chunk-seconds:10}") int chunkSeconds,
            GeminiAiService gemini,
            MessageService messageService,
            CallTriageEvents events,
            ObjectMapper objectMapper,
            @Qualifier("callTriageExecutor") Executor executor) {
        this.streamToken = streamToken;
        this.userEmail = userEmail;
        this.chunkBytes = Math.multiplyExact(Math.max(5, Math.min(30, chunkSeconds)), 8_000);
        this.gemini = gemini;
        this.messageService = messageService;
        this.events = events;
        this.objectMapper = objectMapper;
        this.executor = executor;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String expectedPath = "/twilio/stream/" + streamToken;
        String actualPath = session.getUri() == null ? "" : session.getUri().getPath();
        if (streamToken == null || streamToken.isBlank() || userEmail == null || userEmail.isBlank()
                || !MessageDigest.isEqual(expectedPath.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        actualPath.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            session.close(CloseStatus.NOT_ACCEPTABLE.withReason("invalid stream token"));
            return;
        }
        logger.info("Twilio media WebSocket connected");
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        try {
            JsonNode root = objectMapper.readTree(message.getPayload());
            String eventType = root.path("event").asString("");
            switch (eventType) {
                case "start" -> startStream(session, root.path("start"));
                case "media" -> acceptMedia(session, root.path("media"));
                case "stop" -> stopStream(session);
                default -> logger.debug("Ignoring Twilio stream event {}", eventType);
            }
        } catch (Exception exception) {
            logger.warn("Could not process Twilio media WebSocket message: {}", exception.getMessage());
            StreamState state = streams.get(session.getId());
            if (state != null) {
                publishError(state, "Não foi possível processar um trecho da chamada.");
            }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        stopStream(session);
        logger.info("Twilio media WebSocket closed with status {}", status.getCode());
    }

    private void startStream(WebSocketSession session, JsonNode start) {
        String callSid = start.path("callSid").asString("unknown");
        String caller = start.path("customParameters").path("caller").asString("");
        long alertId;
        try {
            alertId = Long.parseLong(start.path("customParameters").path("alertId").asString(""));
        } catch (NumberFormatException exception) {
            logger.warn("Twilio stream {} did not include a valid alert ID", callSid);
            return;
        }
        StreamState state = new StreamState(userEmail, callSid, alertId);
        streams.put(session.getId(), state);
        events.publish(userEmail, "inicio", Map.of(
                "callSid", callSid,
                "alertId", alertId,
                "telefone", caller,
                "mensagem", "A chamada começou a ser analisada."));
        logger.info("Started in-memory triage stream for Twilio call {}", callSid);
    }

    private void acceptMedia(WebSocketSession session, JsonNode media) {
        StreamState state = streams.get(session.getId());
        if (state == null || state.closing) return;
        String encoded = media.path("payload").asString("");
        if (encoded.isBlank()) return;
        byte[] bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length > 64_000) {
            throw new IllegalArgumentException("Twilio enviou um quadro de áudio maior que o limite permitido");
        }
        String track = media.path("track").asString("inbound");
        if (!"inbound".equals(track) && !"outbound".equals(track)) {
            track = "inbound";
        }
        synchronized (state) {
            ByteArrayOutputStream trackAudio = state.audioByTrack.computeIfAbsent(track,
                    ignored -> new ByteArrayOutputStream());
            trackAudio.writeBytes(bytes);
            if (trackAudio.size() >= chunkBytes) {
                enqueueChunk(state, track, trackAudio.toByteArray());
                trackAudio.reset();
            }
        }
    }

    private void stopStream(WebSocketSession session) {
        StreamState state = streams.remove(session.getId());
        if (state == null) return;
        synchronized (state) {
            state.closing = true;
            state.audioByTrack.forEach((track, audio) -> {
                if (audio.size() > 0) {
                    enqueueChunk(state, track, audio.toByteArray());
                    audio.reset();
                }
            });
            state.pipeline = state.pipeline.whenComplete((ignored, error) -> {
                events.publish(state.email, "fim", Map.of("callSid", state.callSid,
                        "mensagem", "A chamada terminou."));
            });
        }
    }

    private void enqueueChunk(StreamState state, String track, byte[] muLaw) {
        byte[] audioCopy = muLaw.clone();
        state.pipeline = state.pipeline.handle((ignored, priorError) -> null)
                .thenRunAsync(() -> analyzeChunk(state, track, audioCopy), executor);
    }

    private void analyzeChunk(StreamState state, String track, byte[] muLaw) {
        try {
            String transcript = gemini.transcribe(new AudioFile(MuLawWavEncoder.toWav(muLaw), "wav")).trim();
            if (transcript.isBlank() || "VAZIO".equalsIgnoreCase(transcript)) return;
            CallRiskResult risk = gemini.analyze(transcript);
            Message savedTranscript = messageService.createCallTranscript(state.alertId, state.email, transcript);
            events.publish(state.email, "chat-message", Map.of(
                    "alertId", state.alertId,
                    "message", new MessageResponse(savedTranscript.getId(), savedTranscript.getContent(),
                            savedTranscript.getSender(), savedTranscript.getSource(), savedTranscript.getCreatedAt())));
            List<Map<String, String>> signals = risk.signals().stream()
                    .map(signal -> Map.of(
                            "tipo", signal.type(),
                            "descricao", signal.description(),
                            "evidencia", signal.evidenceText()))
                    .toList();
            String highestRisk = "Nenhum sinal específico foi identificado.";
            for (Signal signal : risk.signals()) {
                if (signal.description() != null && !signal.description().isBlank()) {
                    highestRisk = signal.description();
                    break;
                }
            }
            events.publish(state.email, "analise", Map.of(
                    "callSid", state.callSid,
                    "faixa", track,
                    "transcricao", transcript,
                    "risco", risk.riskScore(),
                    "nivel", risk.riskLevel().name().toLowerCase(java.util.Locale.ROOT),
                    "sinais", signals,
                    "recomendacao", risk.recommendation().name(),
                    "maiorRisco", highestRisk,
                    "confianca", risk.confidence()));
            logger.info("Completed live risk analysis for Twilio call {} with score {}",
                    state.callSid, risk.riskScore());
        } catch (Exception exception) {
            logger.warn("Could not analyze an audio chunk for Twilio call {}: {}",
                    state.callSid, exception.getMessage());
            publishError(state, "A análise deste trecho falhou. A chamada continua normalmente.");
        } finally {
            // Audio bytes are never persisted and are released after the chunk is processed.
            java.util.Arrays.fill(muLaw, (byte) 0);
        }
    }

    private void publishError(StreamState state, String message) {
        events.publish(state.email, "erro", Map.of("callSid", state.callSid, "mensagem", message));
    }
}

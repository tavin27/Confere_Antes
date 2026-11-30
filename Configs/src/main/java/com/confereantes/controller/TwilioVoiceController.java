package com.confereantes.controller;

import java.util.Map;

import com.confereantes.repository.UserRepository;
import com.confereantes.dto.AlertRequest;
import com.confereantes.dto.AlertResponse;
import com.confereantes.service.AlertService;
import com.twilio.security.RequestValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Twilio inbound-call webhook: streams the caller audio, then dials the configured phone. */
@RestController
public class TwilioVoiceController {

    private static final Logger logger = LoggerFactory.getLogger(TwilioVoiceController.class);

    private final String publicBaseUrl;
    private final String forwardTo;
    private final String userEmail;
    private final String authToken;
    private final String streamToken;
    private final boolean announce;
    private final UserRepository users;
    private final AlertService alerts;

    public TwilioVoiceController(
            @Value("${triage.public-base-url:}") String publicBaseUrl,
            @Value("${triage.forward-to:}") String forwardTo,
            @Value("${triage.user-email:}") String userEmail,
            @Value("${triage.twilio-auth-token:}") String authToken,
            @Value("${triage.stream-token:}") String streamToken,
            @Value("${triage.announce:false}") boolean announce,
            UserRepository users,
            AlertService alerts) {
        this.publicBaseUrl = publicBaseUrl == null ? "" : publicBaseUrl.trim().replaceAll("/+$", "");
        this.forwardTo = forwardTo == null ? "" : forwardTo.trim();
        this.userEmail = userEmail == null ? "" : userEmail.trim();
        this.authToken = authToken == null ? "" : authToken.trim();
        this.streamToken = streamToken == null ? "" : streamToken.trim();
        this.announce = announce;
        this.users = users;
        this.alerts = alerts;
    }

    /** Public, secret-free probe to confirm that the Twilio webhook is deployed. */
    @GetMapping(value = "/voice", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> voiceStatus() {
        boolean configured = configurationReady();
        return ResponseEntity.status(configured ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of(
                        "endpoint", "/voice",
                        "webhookMethod", "POST",
                        "status", configured ? "ready" : "configuration_missing"));
    }

    @PostMapping(value = "/voice", produces = MediaType.APPLICATION_XML_VALUE)
    public ResponseEntity<String> incomingCall(
            @RequestParam MultiValueMap<String, String> parameters,
            @RequestHeader(value = "X-Twilio-Signature", required = false) String signature) {
        logger.info("Received Twilio voice webhook for call {}", parameters.getFirst("CallSid"));
        if (!configurationReady()) {
            logger.error("Twilio triage is not fully configured; incoming call rejected");
            return xmlResponse(HttpStatus.SERVICE_UNAVAILABLE,
                    "<Response><Say language=\"pt-BR\">O serviço de triagem está temporariamente indisponível.</Say><Hangup/></Response>");
        }
        if (!isValidTwilioRequest(parameters, signature)) {
            logger.warn("Rejected /voice webhook with invalid Twilio signature");
            return xmlResponse(HttpStatus.FORBIDDEN, "<Response><Hangup/></Response>");
        }
        if (users.findByEmail(userEmail).isEmpty()) {
            logger.error("TRIAGE_USER_EMAIL does not match an application account");
            return xmlResponse(HttpStatus.SERVICE_UNAVAILABLE,
                    "<Response><Say language=\"pt-BR\">O responsável pela triagem não está configurado.</Say><Hangup/></Response>");
        }

        String callerValue = parameters.getFirst("From");
        AlertRequest alertRequest = new AlertRequest();
        alertRequest.setContactChannel(com.confereantes.model.enums.ContactChannel.LIGACAO);
        alertRequest.setContactValue(callerValue);
        AlertResponse alert = alerts.createAlert(alertRequest, userEmail);
        String caller = escapeXml(callerValue);
        String streamUrl = publicBaseUrl.replaceFirst("^https://", "wss://")
                .replaceFirst("^http://", "ws://") + "/twilio/stream/" + streamToken;
        StringBuilder twiml = new StringBuilder("<Response>");
        if (announce) {
            twiml.append("<Say language=\"pt-BR\">Esta chamada poderá ser analisada automaticamente para identificar possíveis golpes.</Say>");
        }
        twiml.append("<Start><Stream name=\"confere-antes\" url=\"")
                .append(escapeXml(streamUrl))
                .append("\" track=\"both_tracks\"><Parameter name=\"caller\" value=\"")
                .append(caller)
                .append("\"/><Parameter name=\"alertId\" value=\"")
                .append(alert.getId())
                .append("\"/></Stream></Start>")
                .append("<Dial answerOnBridge=\"true\" timeout=\"30\">")
                .append(escapeXml(forwardTo))
                .append("</Dial></Response>");
        return xmlResponse(HttpStatus.OK, twiml.toString());
    }

    private boolean configurationReady() {
        return !publicBaseUrl.isBlank() && !forwardTo.isBlank() && !userEmail.isBlank()
                && !authToken.isBlank() && !streamToken.isBlank();
    }

    private boolean isValidTwilioRequest(MultiValueMap<String, String> parameters, String signature) {
        if (signature == null || signature.isBlank()) {
            logger.warn("Twilio signature header missing or blank");
            return false;
        }
        try {
            Map<String, String> values = parameters.toSingleValueMap();
            String expectedUrl = publicBaseUrl + "/voice";
            logger.info("Validating Twilio request: url={} signatureLength={} paramsCount={}",
                    expectedUrl, signature.length(), values.size());
            boolean valid = new RequestValidator(authToken).validate(expectedUrl, values, signature);
            if (!valid) {
                logger.warn("Twilio signature mismatch: url={} tokenLength={} signatureLength={} params={}",
                        expectedUrl, authToken.length(), signature.length(), values.keySet());
            } else {
                logger.info("Twilio signature validation SUCCESS");
            }
            return valid;
        } catch (RuntimeException exception) {
            logger.warn("Twilio request signature validation failed: {}", exception.getMessage(), exception);
            return false;
        }
    }

    private ResponseEntity<String> xmlResponse(HttpStatus status, String xml) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_XML).body(xml);
    }

    private String escapeXml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}

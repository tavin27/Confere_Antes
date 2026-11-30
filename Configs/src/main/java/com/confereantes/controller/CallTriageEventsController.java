package com.confereantes.controller;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.confereantes.service.CallTriageEvents;

import java.util.Map;

@RestController
@RequestMapping("/events")
public class CallTriageEventsController {

    private final CallTriageEvents events;

    public CallTriageEventsController(CallTriageEvents events) {
        this.events = events;
    }

    @PostMapping("/ticket")
    public Map<String, String> createTicket(Authentication authentication) {
        return Map.of("ticket", events.issueTicket(authentication.getName()));
    }

    @GetMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<?> subscribe(@RequestParam String ticket) {
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noCache())
                    .header("X-Accel-Buffering", "no")
                    .body(events.subscribe(ticket));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.status(401).body(Map.of("message", exception.getMessage()));
        }
    }
}

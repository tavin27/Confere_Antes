package com.confereantes.config;

import com.confereantes.service.TwilioMediaStreamHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class CallTriageWebSocketConfig implements WebSocketConfigurer {

    private final TwilioMediaStreamHandler handler;

    public CallTriageWebSocketConfig(TwilioMediaStreamHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/twilio/stream/**");
    }
}

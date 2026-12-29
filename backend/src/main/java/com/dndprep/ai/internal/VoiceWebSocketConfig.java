package com.dndprep.ai.internal;

import com.dndprep.identity.WebSocketOriginHandshakeInterceptor;
import com.dndprep.shared.config.AppProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration(proxyBeanMethods = false)
@EnableWebSocket
class VoiceWebSocketConfig implements WebSocketConfigurer {

    private final VoiceWebSocketHandler handler;
    private final WebSocketOriginHandshakeInterceptor originInterceptor;
    private final VoiceHandshakeInterceptor voiceInterceptor;
    private final AppProperties properties;

    VoiceWebSocketConfig(
        VoiceWebSocketHandler handler,
        WebSocketOriginHandshakeInterceptor originInterceptor,
        VoiceHandshakeInterceptor voiceInterceptor,
        AppProperties properties
    ) {
        this.handler = handler;
        this.originInterceptor = originInterceptor;
        this.voiceInterceptor = voiceInterceptor;
        this.properties = properties;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/voice/{sessionId}")
            .addInterceptors(originInterceptor, voiceInterceptor)
            .setAllowedOrigins(properties.allowedOrigins().toArray(String[]::new));
    }
}

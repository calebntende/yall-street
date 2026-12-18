package com.neueda.leap.config;

import com.neueda.leap.ws.StompSessionExpiry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final long HEARTBEAT_MS = 10_000;

    private final StompSecurityInterceptor securityInterceptor;
    private final StompSessionExpiry sessionExpiry;
    private final String[] allowedOrigins;
    private final boolean relayEnabled;
    private final String relayHost;
    private final int relayPort;
    private final String relayVirtualHost;
    private final String relayLogin;
    private final String relayPasscode;

    public WebSocketConfig(StompSecurityInterceptor securityInterceptor, StompSessionExpiry sessionExpiry,
            @Value("${app.websocket.allowed-origins}") String[] allowedOrigins,
            @Value("${app.websocket.relay.enabled:false}") boolean relayEnabled,
            @Value("${app.websocket.relay.host:localhost}") String relayHost,
            @Value("${app.websocket.relay.port:61613}") int relayPort,
            @Value("${app.websocket.relay.virtual-host:/}") String relayVirtualHost,
            @Value("${app.websocket.relay.login:leap_local}") String relayLogin,
            @Value("${app.websocket.relay.passcode:local-only-change-me}") String relayPasscode) {
        this.securityInterceptor = securityInterceptor;
        this.sessionExpiry = sessionExpiry;
        this.allowedOrigins = allowedOrigins;
        this.relayEnabled = relayEnabled;
        this.relayHost = relayHost;
        this.relayPort = relayPort;
        this.relayVirtualHost = relayVirtualHost;
        this.relayLogin = relayLogin;
        this.relayPasscode = relayPasscode;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws").setAllowedOrigins(allowedOrigins);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
        if (relayEnabled) {
            registry.enableStompBrokerRelay("/topic", "/queue")
                    .setRelayHost(relayHost).setRelayPort(relayPort)
                    .setVirtualHost(relayVirtualHost)
                    .setClientLogin(relayLogin).setClientPasscode(relayPasscode)
                    .setSystemLogin(relayLogin).setSystemPasscode(relayPasscode)
                    // Same cadence as the browser and the in-memory broker, so a dead relay link is noticed in ~20 s.
                    .setSystemHeartbeatSendInterval(HEARTBEAT_MS).setSystemHeartbeatReceiveInterval(HEARTBEAT_MS);
            registry.configureBrokerChannel().interceptors(new ChannelInterceptor() {
                @Override
                public Message<?> preSend(Message<?> message, MessageChannel channel) {
                    return toRabbitTopicDestination(message);
                }
            });
        } else {
            ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
            scheduler.setPoolSize(1);
            scheduler.setThreadNamePrefix("stomp-heartbeat-");
            scheduler.initialize();
            registry.enableSimpleBroker("/topic", "/queue")
                    .setHeartbeatValue(new long[] {HEARTBEAT_MS, HEARTBEAT_MS})
                    .setTaskScheduler(scheduler);
        }
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.addDecoratorFactory(sessionExpiry.decorator());
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(securityInterceptor);
    }

    static Message<?> toRabbitTopicDestination(Message<?> message) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(message);
        String destination = accessor.getDestination();
        if (destination == null || !destination.startsWith("/topic/")) {
            return message;
        }

        String routingKey = destination.substring("/topic/".length());
        if (!routingKey.contains("/")) {
            return message;
        }

        // RabbitMQ topic routing keys use dots rather than nested path separators.
        accessor.setDestination("/topic/" + routingKey.replace('/', '.'));
        return MessageBuilder.createMessage(message.getPayload(), accessor.getMessageHeaders());
    }
}

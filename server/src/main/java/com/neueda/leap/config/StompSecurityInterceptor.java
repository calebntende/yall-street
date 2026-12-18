package com.neueda.leap.config;

import com.neueda.leap.security.JwtService;
import com.neueda.leap.ws.StompSessionExpiry;
import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

/** Authenticates STOMP CONNECT with the JWT and authorizes every SUBSCRIBE and SEND. Tokens are never logged. */
@Component
public class StompSecurityInterceptor implements ChannelInterceptor {

    private static final Pattern PRICE_TOPIC = Pattern.compile("^/topic/prices\\.[A-Z.\\-]{1,10}$");
    private static final Pattern USER_QUEUE = Pattern.compile(
            "^/user/queue/(orders|positions|portfolio|insights|errors|alerts|notifications)$");
    private static final Pattern COMMAND = Pattern.compile("^/app/(orders\\.(place|cancel|amend)|prices\\.(subscribe|unsubscribe))$");

    private final JwtService jwtService;
    private final StompSessionExpiry expiry;

    public StompSecurityInterceptor(JwtService jwtService, StompSessionExpiry expiry) {
        this.jwtService = jwtService;
        this.expiry = expiry;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) return message;
        StompCommand command = accessor.getCommand();
        switch (command) {
            case CONNECT -> authenticate(accessor);
            case SUBSCRIBE -> {
                requireUser(accessor);
                String destination = accessor.getDestination();
                if ("/topic/admin/trades".equals(destination) || "/topic/admin/metrics".equals(destination)) {
                    requireRole(accessor, "ROLE_ADMIN");
                } else if (destination == null || !(PRICE_TOPIC.matcher(destination).matches()
                        || "/topic/market.indices".equals(destination)
                        || USER_QUEUE.matcher(destination).matches())) {
                    throw new MessagingException("Subscription not permitted");
                }
            }
            case SEND -> {
                requireUser(accessor);
                String destination = accessor.getDestination();
                if (destination == null || !COMMAND.matcher(destination).matches()) {
                    throw new MessagingException("Destination not permitted");
                }
            }
            default -> { }
        }
        return message;
    }

    private void authenticate(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) throw new MessagingException("Authentication required");
        Optional<io.jsonwebtoken.Claims> claims;
        try {
            claims = jwtService.validate(header.substring(7));
        } catch (RuntimeException e) {
            throw new MessagingException("Authentication unavailable");
        }
        io.jsonwebtoken.Claims valid = claims.orElseThrow(() -> new MessagingException("Authentication required"));
        Principal user = new UsernamePasswordAuthenticationToken(valid.getSubject(), null,
                List.of(new SimpleGrantedAuthority("ROLE_" + valid.get("role", String.class))));
        accessor.setUser(user);
        if (valid.getExpiration() != null) expiry.track(accessor.getSessionId(), valid.getExpiration().toInstant());
    }

    private static void requireUser(StompHeaderAccessor accessor) {
        if (accessor.getUser() == null) throw new MessagingException("Authentication required");
    }

    private static void requireRole(StompHeaderAccessor accessor, String role) {
        if (!(accessor.getUser() instanceof Authentication authentication)
                || authentication.getAuthorities().stream().noneMatch(authority -> role.equals(authority.getAuthority()))) {
            throw new MessagingException("Subscription not permitted");
        }
    }
}

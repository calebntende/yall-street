// CONFIG: security rules for the whole server.
//  - Passwords are hashed with BCrypt.
//  - No server-side sessions: every request must carry its own JWT (stateless).
//  - Public: the test home page, register, login and hello. Everything else needs a valid token.
package com.neueda.leap.config;

import com.neueda.leap.security.JwtAuthFilter;
import com.neueda.leap.security.JwtService;
import com.neueda.leap.exception.ApiErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class SecurityConfig {

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtService jwtService, ObjectMapper objectMapper) throws Exception {
        http
                .csrf(csrf -> csrf.disable()) // not needed: we use tokens in a header, not cookies
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                    .requestMatchers(new AntPathRequestMatcher("/", "GET"),
                        new AntPathRequestMatcher("/index.html", "GET"),
                        new AntPathRequestMatcher("/dashboard.html", "GET"),
                        new AntPathRequestMatcher("/orders.html", "GET"),
                        new AntPathRequestMatcher("/yall/users/register", "POST"),
                        new AntPathRequestMatcher("/yall/users/login", "POST"),
                        new AntPathRequestMatcher("/yall/hello/**", "GET"),
                        // Browsers cannot send an Authorization header on a WebSocket handshake; the STOMP CONNECT frame is authenticated instead.
                        new AntPathRequestMatcher("/ws/**")).permitAll()
                    // Liveness is public; metrics (consumer lag, outbox backlog, DLT counts) are for operations staff only.
                    .requestMatchers(new AntPathRequestMatcher("/actuator/health/**")).permitAll()
                    .requestMatchers(new AntPathRequestMatcher("/actuator/**")).hasRole("TRADING_OPS")
                    .requestMatchers(new AntPathRequestMatcher("/yall/analytics/**")).hasRole("ANALYST")
                    .requestMatchers("/yall/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                // No/invalid token on a protected endpoint -> clean 401 JSON
                .exceptionHandling(e -> e.authenticationEntryPoint((request, response, ex) -> {
                    response.setStatus(401);
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    objectMapper.writeValue(response.getOutputStream(), ApiErrorResponse.of(
                            "AUTHENTICATION_REQUIRED", "Authentication required."));
                }).accessDeniedHandler((request, response, ex) -> {
                    // Written directly: sendError would re-dispatch to /error, which loses the JWT and turns 403 into 401.
                    response.setStatus(403);
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    objectMapper.writeValue(response.getOutputStream(), ApiErrorResponse.of(
                            "ACCESS_DENIED", "You do not have access to this resource."));
                }))
                .addFilterBefore(new JwtAuthFilter(jwtService, objectMapper), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}

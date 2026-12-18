package com.neueda.leap.ws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.config.StompSecurityInterceptor;
import com.neueda.leap.security.JwtService;
import com.neueda.leap.service.OrderService;
import com.neueda.leap.service.OrderService.OrderResult;
import io.jsonwebtoken.Claims;
import java.math.BigDecimal;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class WebSocketLogicTest {

    static final class MutableClock extends Clock {
        long now = 1_000_000;
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now); }
    }

    private static Message<byte[]> frame(StompCommand command, String destination, String authorization, Principal user) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        if (destination != null) accessor.setDestination(destination);
        if (authorization != null) accessor.addNativeHeader("Authorization", authorization);
        if (user != null) accessor.setUser(user);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private final StompSessionExpiry expiry = new StompSessionExpiry(new MutableClock());
    private final JwtService jwt = mock(JwtService.class);
    private final MessageChannel channel = mock(MessageChannel.class);
    private final StompSecurityInterceptor interceptor = new StompSecurityInterceptor(jwt, expiry);
    private final Principal alice = () -> "alice";

    @Test
    void connectWithoutOrWithBadTokenIsRejected() {
        when(jwt.validate("bad")).thenReturn(Optional.empty());
        assertThrows(MessagingException.class, () -> interceptor.preSend(frame(StompCommand.CONNECT, null, null, null), channel));
        assertThrows(MessagingException.class, () -> interceptor.preSend(frame(StompCommand.CONNECT, null, "Bearer bad", null), channel));
    }

    @Test
    void connectWithValidTokenSetsThePrincipal() {
        Claims claims = mock(Claims.class);
        when(claims.getSubject()).thenReturn("alice");
        when(claims.get("role", String.class)).thenReturn("USER");
        when(jwt.validate("good")).thenReturn(Optional.of(claims));
        Message<?> out = interceptor.preSend(frame(StompCommand.CONNECT, null, "Bearer good", null), channel);
        assertEquals("alice", SimpMessageHeaderAccessor.getUser(out.getHeaders()).getName());
    }

    @Test
    void subscribeAndSendAreAuthorized() {
        interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/prices.AAPL", null, alice), channel);
        interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/user/queue/orders", null, alice), channel);
        interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/user/queue/portfolio", null, alice), channel);
        interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/user/queue/insights", null, alice), channel);
        Principal admin = new UsernamePasswordAuthenticationToken("admin", null,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/admin/trades", null, admin), channel);
        interceptor.preSend(frame(StompCommand.SEND, "/app/orders.place", null, alice), channel);
        assertThrows(MessagingException.class,
                () -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/admin/trades", null, alice), channel));
        for (String denied : new String[] {"/queue/orders", "/user/bob/queue/orders", "/user/bob/queue/insights",
                "/topic/prices.<script>", "/topic/other"}) {
            assertThrows(MessagingException.class, () -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, denied, null, alice), channel), denied);
        }
        assertThrows(MessagingException.class, () -> interceptor.preSend(frame(StompCommand.SEND, "/topic/prices.AAPL", null, alice), channel));
        assertThrows(MessagingException.class, () -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/prices.AAPL", null, null), channel));
    }

    @Test
    void priceStreamerCoalescesAndSkipsUnchangedPrices() {
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        MutableClock clock = new MutableClock();
        PriceStreamer streamer = new PriceStreamer(template, clock, 200);
        assertTrue(streamer.publish("AAPL", new BigDecimal("10.00")));
        clock.now += 50;
        assertFalse(streamer.publish("AAPL", new BigDecimal("10.10")), "inside the interval");
        assertTrue(streamer.publish("MSFT", new BigDecimal("5.00")), "other symbols are independent");
        clock.now += 200;
        assertFalse(streamer.publish("AAPL", new BigDecimal("10.00")), "unchanged price");
        assertTrue(streamer.publish("AAPL", new BigDecimal("10.20")));
        verify(template, times(2)).convertAndSend(eq("/topic/prices.AAPL"), any(PriceStreamer.PriceTick.class));
    }

    @Test
    void aTickHeldBackByTheRateLimitIsSentLaterAndNewerOnesReplaceIt() {
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        MutableClock clock = new MutableClock();
        PriceStreamer streamer = new PriceStreamer(template, clock, 200);
        streamer.publish("AAPL", new BigDecimal("10.00"));
        clock.now += 50;
        streamer.publish("AAPL", new BigDecimal("10.10"));
        clock.now += 50;
        streamer.publish("AAPL", new BigDecimal("10.20"));
        streamer.flushPending();
        verify(template, times(1)).convertAndSend(eq("/topic/prices.AAPL"), any(PriceStreamer.PriceTick.class));
        clock.now += 200;
        streamer.flushPending();
        org.mockito.ArgumentCaptor<PriceStreamer.PriceTick> sent = org.mockito.ArgumentCaptor.forClass(PriceStreamer.PriceTick.class);
        verify(template, times(2)).convertAndSend(eq("/topic/prices.AAPL"), sent.capture());
        assertEquals(new BigDecimal("10.20"), sent.getValue().price());
        assertEquals(2, sent.getValue().seq());
        streamer.flushPending();
        verify(template, times(2)).convertAndSend(eq("/topic/prices.AAPL"), any(PriceStreamer.PriceTick.class));
    }

    @Test
    void connectRegistersTheTokenExpiryAndExpiredSocketsAreClosed() throws Exception {
        Claims claims = mock(Claims.class);
        when(claims.getSubject()).thenReturn("alice");
        when(claims.get("role", String.class)).thenReturn("USER");
        when(claims.getExpiration()).thenReturn(java.util.Date.from(Instant.ofEpochMilli(2_000_000)));
        when(jwt.validate("good")).thenReturn(Optional.of(claims));
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setSessionId("s1");
        accessor.addNativeHeader("Authorization", "Bearer good");
        accessor.setLeaveMutable(true);
        interceptor.preSend(MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()), channel);

        org.springframework.web.socket.WebSocketSession socket = mock(org.springframework.web.socket.WebSocketSession.class);
        when(socket.getId()).thenReturn("s1");
        var decorated = expiry.decorator().decorate(mock(org.springframework.web.socket.WebSocketHandler.class));
        try { decorated.afterConnectionEstablished(socket); } catch (Exception e) { throw new AssertionError(e); }

        assertEquals(0, expiry.sweep(Instant.ofEpochMilli(1_999_999)));
        assertEquals(1, expiry.sweep(Instant.ofEpochMilli(2_000_000)));
        verify(socket).close(org.mockito.ArgumentMatchers.argThat(s -> s.getCode() == 1008));
        assertEquals(0, expiry.sweep(Instant.ofEpochMilli(3_000_000)), "closed once");
    }

    private static OrderResult executed(long id) {
        return new OrderResult(HttpStatus.CREATED, id, "BUY", "EXECUTED", "AAPL", BigDecimal.ONE,
                BigDecimal.TEN, BigDecimal.TEN, null, null, null, null);
    }

    private static OrderResult rejected() {
        return new OrderResult(HttpStatus.CONFLICT, 9L, "BUY", "REJECTED", "AAPL", BigDecimal.ONE,
                BigDecimal.TEN, BigDecimal.TEN, null, null, "INSUFFICIENT_FUNDS", "There is not enough cash for this order.");
    }

    @Test
    void replayedOrderIsResentToTheClientWithoutAnErrorOrASecondTrade() {
        OrderService orders = mock(OrderService.class);
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        OrderResult replay = new OrderResult(HttpStatus.CREATED, 1L, "BUY", "EXECUTED", "AAPL", BigDecimal.ONE,
                BigDecimal.TEN, BigDecimal.TEN, null, null, null, null, true);
        when(orders.placeOrder(any(), any(), any(), anyInt(), any())).thenReturn(replay);
        OrderStompController controller = new OrderStompController(orders, template, new MutableClock());
        controller.place(new OrderStompController.PlaceOrder("c-1", "BUY", "AAPL", 1), alice);
        verify(template, times(1)).convertAndSendToUser(eq("alice"), eq("/queue/orders"), any(OrderEventPublisher.OrderUpdate.class));
        verify(template, never()).convertAndSendToUser(eq("alice"), eq("/queue/errors"), any());
    }

    @Test
    void freshExecutedOrderIsNotPushedByTheController() {
        OrderService orders = mock(OrderService.class);
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        when(orders.placeOrder(any(), any(), any(), anyInt(), any())).thenReturn(executed(1));
        OrderStompController controller = new OrderStompController(orders, template, new MutableClock());
        controller.place(new OrderStompController.PlaceOrder("c-1", "BUY", "AAPL", 1), alice);
        verify(template, never()).convertAndSendToUser(any(), any(), any());
    }

    @Test
    void limitOrderCommandPassesItsPriceToTheOrderService() {
        OrderService orders = mock(OrderService.class);
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        BigDecimal limitPrice = new BigDecimal("90.0000");
        OrderResult pending = new OrderResult(HttpStatus.ACCEPTED, 5L, "BUY", "PENDING", "AAPL", BigDecimal.ONE,
                null, null, null, null, null, "Your limit order is pending.", false, "LIMIT", limitPrice);
        when(orders.placeOrder(eq("BUY"), eq("alice"), eq("AAPL"), eq(1), eq("LIMIT"), eq(limitPrice), eq("c-limit")))
                .thenReturn(pending);
        OrderStompController controller = new OrderStompController(orders, template, new MutableClock());

        controller.place(new OrderStompController.PlaceOrder("c-limit", "BUY", "AAPL", 1, "LIMIT", limitPrice), alice);

        verify(orders).placeOrder("BUY", "alice", "AAPL", 1, "LIMIT", limitPrice, "c-limit");
    }

    @Test
    void rejectionsGoToTheErrorQueueAndAllowARetry() {
        OrderService orders = mock(OrderService.class);
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        when(orders.placeOrder(any(), any(), any(), anyInt(), any())).thenReturn(rejected()).thenReturn(executed(2));
        OrderStompController controller = new OrderStompController(orders, template, new MutableClock());
        OrderStompController.PlaceOrder command = new OrderStompController.PlaceOrder("c-2", "BUY", "AAPL", 1);
        controller.place(command, alice);
        verify(template).convertAndSendToUser(eq("alice"), eq("/queue/errors"),
                eq(new OrderStompController.StompError("INSUFFICIENT_FUNDS", "There is not enough cash for this order.", "c-2")));
        controller.place(command, alice);
        verify(orders, times(2)).placeOrder("BUY", "alice", "AAPL", 1, "c-2");
    }

    @Test
    void commandsAreRateLimitedPerUser() {
        OrderService orders = mock(OrderService.class);
        when(orders.placeOrder(any(), any(), any(), anyInt(), any())).thenReturn(executed(1));
        MutableClock clock = new MutableClock();
        OrderStompController controller = new OrderStompController(orders, mock(SimpMessagingTemplate.class), clock);
        for (int i = 0; i < OrderStompController.MAX_COMMANDS; i++) {
            controller.place(new OrderStompController.PlaceOrder("id-" + i, "BUY", "AAPL", 1), alice);
        }
        assertThrows(OrderStompController.RateLimited.class,
                () -> controller.place(new OrderStompController.PlaceOrder("id-x", "BUY", "AAPL", 1), alice));
        verify(orders, never()).placeOrder(any(), any(), any(), anyInt(), eq("id-x"));
        clock.now += OrderStompController.WINDOW_MS + 1;
        controller.place(new OrderStompController.PlaceOrder("id-y", "BUY", "AAPL", 1), alice);
    }

    @Test
    void cancelAndAmendReturnNotSupportedErrors() {
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        OrderStompController controller = new OrderStompController(mock(OrderService.class), template, new MutableClock());
        controller.cancel(alice);
        controller.amend(alice);
        verify(template, times(2)).convertAndSendToUser(eq("alice"), eq("/queue/errors"), any(OrderStompController.StompError.class));
    }
}

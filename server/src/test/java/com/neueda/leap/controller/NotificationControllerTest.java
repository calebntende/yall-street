package com.neueda.leap.controller;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

class NotificationControllerTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final UserRepository users = mock(UserRepository.class);
    private final User user = mock(User.class);
    private final NotificationController controller = new NotificationController(jdbc, users, true);
    private final Authentication authentication = new UsernamePasswordAuthenticationToken("alice", "n/a");

    @BeforeEach
    void setUp() {
        when(users.findByUsername("alice")).thenReturn(Optional.of(user));
        when(user.getId()).thenReturn(42L);
    }

    @Test
    void marksOnlyAnOwnedNotificationAsRead() {
        when(jdbc.update(anyString(), eq(7L), eq(42L))).thenReturn(1);

        controller.markRead(7L, authentication);

        verify(jdbc).update(anyString(), eq(7L), eq(42L));
    }

    @Test
    void markAllReadOnlyAffectsNotificationsThroughSnapshotId() {
        controller.markAllRead(authentication, 9L);

        verify(jdbc).update(org.mockito.ArgumentMatchers.contains("id <= ?"), eq(42L), eq(9L));
    }

    @Test
    void doesNotAllowMarkingAnotherUsersNotification() {
        when(jdbc.update(anyString(), eq(7L), eq(42L))).thenReturn(0);

        assertThrows(ResponseStatusException.class, () -> controller.markRead(7L, authentication));
    }
}

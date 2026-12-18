package com.neueda.leap.controller;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.exception.UserException;
import com.neueda.leap.service.UserService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class UserControllerTest {

    private final UserService userService = mock(UserService.class);
    private final UserController controller = new UserController(userService);

    @Test
    void adminCannotReadAnotherUsersProfile() {
        var admin = new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        assertThrows(UserException.class, () -> controller.get("alice", admin));
        verify(userService, never()).getByUsername("alice");
    }

    @Test
    void tradingOperationsCanReadAnotherUsersProfile() {
        var tradingOps = new UsernamePasswordAuthenticationToken(
                "bob", null, List.of(new SimpleGrantedAuthority("ROLE_TRADING_OPS")));

        controller.get("alice", tradingOps);

        verify(userService).getByUsername("alice");
    }
}

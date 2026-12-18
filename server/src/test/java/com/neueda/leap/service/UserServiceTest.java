package com.neueda.leap.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.dto.RegisterRequest;
import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.Role;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.security.JwtService;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

class UserServiceTest {

    private final UserRepository users = org.mockito.Mockito.mock(UserRepository.class);
    private final AccountBalanceRepository accounts = org.mockito.Mockito.mock(AccountBalanceRepository.class);
    private final PasswordEncoder passwords = org.mockito.Mockito.mock(PasswordEncoder.class);
    private final JwtService jwtService = org.mockito.Mockito.mock(JwtService.class);
    private final WatchlistService watchlists = org.mockito.Mockito.mock(WatchlistService.class);
    private final UserService service = new UserService(users, accounts, passwords, jwtService, watchlists);

    @Test
    void registrationCreatesAccountWithOneHundredThousandCash() {
        User savedUser = org.mockito.Mockito.mock(User.class);
        when(users.existsByUsername("new-client")).thenReturn(false);
        when(users.existsByEmail("new-client@example.com")).thenReturn(false);
        when(passwords.encode(anyString())).thenReturn("password-hash");
        when(users.save(any(User.class))).thenReturn(savedUser);
        when(savedUser.getId()).thenReturn(42L);
        when(savedUser.getUsername()).thenReturn("new-client");
        when(savedUser.getEmail()).thenReturn("new-client@example.com");
        when(savedUser.getRole()).thenReturn(Role.CLIENT);

        service.register(new RegisterRequest(
                "new-client",
                "new-client@example.com",
                "secure-password",
                "01/01/1990",
                null,
                null,
                null,
                null,
                null));

        ArgumentCaptor<AccountBalance> account = ArgumentCaptor.forClass(AccountBalance.class);
        verify(accounts).save(account.capture());
        assertEquals(new BigDecimal("100000.0000"), account.getValue().getCashBalance());
        assertEquals(new BigDecimal("100000.0000"), account.getValue().getInceptionValue());
        verify(watchlists).initializeDefaults(42L);
    }
}

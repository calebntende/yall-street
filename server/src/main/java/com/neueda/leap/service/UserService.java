// SERVICE: user business logic - register, sign in (issues a JWT), sign out, look up, greet.
// Called by the controllers; uses the repository and the password encoder.
package com.neueda.leap.service;

import com.neueda.leap.dto.AuthResponse;
import com.neueda.leap.dto.LoginRequest;
import com.neueda.leap.dto.RegisterRequest;
import com.neueda.leap.dto.UserResponse;
import com.neueda.leap.exception.UserException;
import com.neueda.leap.exception.UserException.Type;
import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.security.JwtService;
import com.neueda.leap.security.JwtService.IssuedToken;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private static final BigDecimal NEW_USER_STARTING_CASH = new BigDecimal("100000.0000");
    private static final DateTimeFormatter DATE_OF_BIRTH_FORMAT =
            DateTimeFormatter.ofPattern("MM/dd/uuuu").withResolverStyle(ResolverStyle.STRICT);

    private final UserRepository userRepository;
    private final AccountBalanceRepository accountBalanceRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService; // creates/revokes sign-in tokens
    private final WatchlistService watchlistService;

    public UserService(
            UserRepository userRepository,
            AccountBalanceRepository accountBalanceRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            WatchlistService watchlistService) {
        this.userRepository = userRepository;
        this.accountBalanceRepository = accountBalanceRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.watchlistService = watchlistService;
    }

    // Create a new user: reject duplicates, store only the hashed password.
    @Transactional
    public UserResponse register(RegisterRequest request) {
        LocalDate dateOfBirth;
        try {
            dateOfBirth = LocalDate.parse(request.dateOfBirth(), DATE_OF_BIRTH_FORMAT);
        } catch (DateTimeParseException ex) {
            throw new UserException(Type.INVALID_REQUEST, "Date of birth must be a valid MM/DD/YYYY date");
        }
        if (dateOfBirth.getYear() < 1) {
            throw new UserException(Type.INVALID_REQUEST, "Date of birth must be a valid MM/DD/YYYY date");
        }
        if (dateOfBirth.plusYears(18).isAfter(LocalDate.now())) {
            throw new UserException(Type.INVALID_REQUEST, "You must be at least 18 years old to register");
        }

        if (userRepository.existsByUsername(request.username())) {
            throw new UserException(Type.USERNAME_TAKEN, "Username already taken");
        }
        if (userRepository.existsByEmail(request.email())) {
            throw new UserException(Type.EMAIL_TAKEN, "Email already registered");
        }
        User user = new User(request.username(), request.email(),
                passwordEncoder.encode(request.password()));
        user.setProfile(dateOfBirth, blankToNull(request.citizenshipStatus()),
                blankToNull(request.streetAddress()), blankToNull(request.city()),
                blankToNull(request.state()), blankToNull(request.zipCode()));
        User savedUser = userRepository.save(user);
        accountBalanceRepository.save(new AccountBalance(savedUser.getId(), NEW_USER_STARTING_CASH));
        watchlistService.initializeDefaults(savedUser.getId());
        return UserResponse.from(savedUser);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    // Check username + password. Same error for both mistakes so we don't reveal which was wrong.
    // On success: stamp the sign-in time (last_login_at) and hand back a JWT for later requests.
    @Transactional
    public AuthResponse login(LoginRequest request) {
        User user = userRepository.findByUsername(request.username())
                .filter(u -> passwordEncoder.matches(request.password(), u.getPasswordHash()))
                .orElseThrow(() -> new UserException(Type.BAD_CREDENTIALS, "Invalid username or password"));
        user.recordLogin(LocalDateTime.now());
        IssuedToken issued = jwtService.generateToken(user);
        return new AuthResponse(issued.value(), issued.expiresAt(), UserResponse.from(userRepository.save(user)));
    }

    // Sign-out: revoke the token so it can't be used again.
    public void logout(String token) {
        jwtService.revoke(token);
    }

    // Look up one user by username (used by /me and /{username}).
    public UserResponse getByUsername(String username) {
        return userRepository.findByUsername(username)
                .map(UserResponse::from)
                .orElseThrow(() -> new UserException(Type.NOT_FOUND, "User not found"));
    }

    // The signed-in user's own personal details.
    public com.neueda.leap.dto.ProfileResponse getProfile(String username) {
        return userRepository.findByUsername(username)
                .map(com.neueda.leap.dto.ProfileResponse::from)
                .orElseThrow(() -> new UserException(Type.NOT_FOUND, "User not found"));
    }

    // Simple greeting used by the hello endpoint.
    public String greet(String username) {
        return "Hello, " + getByUsername(username).username() + "!";
    }
}

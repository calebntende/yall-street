// CONTROLLER: user endpoints. See api-contract/trading-api.yaml.
// Public: register, login.  Needs a valid JWT: me, logout, get user.
// Flow: controller -> service -> repository -> database.
package com.neueda.leap.controller;

import com.neueda.leap.dto.AuthResponse;
import com.neueda.leap.dto.LoginRequest;
import com.neueda.leap.dto.RegisterRequest;
import com.neueda.leap.dto.UserResponse;
import com.neueda.leap.exception.UserException;
import com.neueda.leap.exception.UserException.Type;
import com.neueda.leap.service.UserService;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/yall/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    // POST /yall/users/register -> 201 with the new user (public)
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse register(@Valid @RequestBody RegisterRequest request) {
        return userService.register(request);
    }

    // POST /yall/users/login -> 200 with a JWT + the user, or 401 if wrong (public)
    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return userService.login(request);
    }

    // POST /yall/users/logout -> revokes the token that was used for this request
    @PostMapping("/logout")
    public Map<String, String> logout(@RequestHeader("Authorization") String authorization) {
        userService.logout(authorization.substring("Bearer ".length()));
        return Map.of("message", "Signed out");
    }

    // GET /yall/users/me -> the signed-in user's own details
    @GetMapping("/me")
    public UserResponse me(Authentication auth) {
        return userService.getByUsername(auth.getName());
    }

    // GET /yall/users/me/profile -> the signed-in user's email, date of birth and address
    @GetMapping("/me/profile")
    public com.neueda.leap.dto.ProfileResponse myProfile(Authentication auth) {
        return userService.getProfile(auth.getName());
    }

    // GET /yall/users/{username} -> a user's details.
    // Clients and admins may only look up themselves; trading staff may look up anyone.
    @GetMapping("/{username}")
    public UserResponse get(@PathVariable String username, Authentication auth) {
        boolean mayLookUpOthers = auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_TRADING_OPS")
                        || a.getAuthority().equals("ROLE_ANALYST"));
        if (!mayLookUpOthers && !auth.getName().equals(username)) {
            throw new UserException(Type.FORBIDDEN, "You can only view your own details");
        }
        return userService.getByUsername(username);
    }
}

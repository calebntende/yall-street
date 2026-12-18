// DTO (response): what sign-in returns - the JWT to send on later requests, when it expires, and the user.
// The client sends the token as the header:  Authorization: Bearer <token>
package com.neueda.leap.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDateTime;

public record AuthResponse(
        String token,
        @JsonFormat(pattern = "dd MMM yyyy HH:mm") LocalDateTime expiresAt,
        UserResponse user) {
}

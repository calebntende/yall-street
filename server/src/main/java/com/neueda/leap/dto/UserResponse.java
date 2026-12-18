// DTO (response): what we send back about a user. Deliberately has NO password/hash.
// lastLoginAt is the time of their most recent sign-in (null if they have never signed in).
// It is shown in a readable form, e.g. "09 Nov 2026 22:37" (day month year hour:minute).
package com.neueda.leap.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.neueda.leap.model.Role;
import com.neueda.leap.model.User;
import java.time.LocalDateTime;

public record UserResponse(
        Long id,
        String username,
        String email,
        Role role,
        @JsonFormat(pattern = "dd MMM yyyy HH:mm") LocalDateTime lastLoginAt) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getUsername(), user.getEmail(),
                user.getRole(), user.getLastLoginAt());
    }
}

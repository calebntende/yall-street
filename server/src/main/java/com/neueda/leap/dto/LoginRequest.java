// DTO (request): the JSON a user sends to sign in.
package com.neueda.leap.dto;

import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank String username,
        @NotBlank String password) {
}

// DTO (request): the JSON a new user sends to register. Validation rules are checked automatically.
package com.neueda.leap.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Size(min = 3, max = 50) String username,
        @NotBlank @Email String email,
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotBlank @Pattern(regexp = "\\d{2}/\\d{2}/\\d{4}") String dateOfBirth,
        @Size(max = 30) String citizenshipStatus,
        @Size(max = 120) String streetAddress,
        @Size(max = 80) String city,
        @Size(max = 50) String state,
        @Size(max = 10) String zipCode) {
}

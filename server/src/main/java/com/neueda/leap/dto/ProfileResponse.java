// DTO (response): a user's own personal details, shown on their account page.
package com.neueda.leap.dto;

import com.neueda.leap.model.User;
import java.time.LocalDate;

public record ProfileResponse(
        String username,
        String email,
        LocalDate dateOfBirth,
        String citizenshipStatus,
        String streetAddress,
        String city,
        String state,
        String zipCode) {

    public static ProfileResponse from(User user) {
        return new ProfileResponse(user.getUsername(), user.getEmail(), user.getDateOfBirth(),
                user.getCitizenshipStatus(), user.getStreetAddress(), user.getCity(),
                user.getState(), user.getZipCode());
    }
}

// MODEL: a Java class that mirrors one database table (users).
package com.neueda.leap.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY) // database generates the id
    private Long id;

    private String username;
    private String email;

    @Column(name = "password_hash")
    private String passwordHash; // BCrypt hash, never the plain password

    @Enumerated(EnumType.STRING)
    private Role role;

    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt; // set by the database default when registered

    @Column(name = "last_login_at")
    private LocalDateTime lastLoginAt; // updated on every successful sign-in

    @Column(name = "date_of_birth")
    private LocalDate dateOfBirth;

    @Column(name = "citizenship_status")
    private String citizenshipStatus;

    @Column(name = "street_address")
    private String streetAddress;

    private String city;
    private String state;

    @Column(name = "zip_code")
    private String zipCode;

    protected User() {} // required by JPA

    // Used when registering a new user; role starts as CLIENT.
    public User(String username, String email, String passwordHash) {
        this.username = username;
        this.email = email;
        this.passwordHash = passwordHash;
        this.role = Role.CLIENT;
    }

    public Long getId() { return id; }
    public String getUsername() { return username; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public Role getRole() { return role; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getLastLoginAt() { return lastLoginAt; }

    public LocalDate getDateOfBirth() { return dateOfBirth; }
    public String getCitizenshipStatus() { return citizenshipStatus; }
    public String getStreetAddress() { return streetAddress; }
    public String getCity() { return city; }
    public String getState() { return state; }
    public String getZipCode() { return zipCode; }

    public void setProfile(LocalDate dateOfBirth, String citizenshipStatus,
            String streetAddress, String city, String state, String zipCode) {
        this.dateOfBirth = dateOfBirth;
        this.citizenshipStatus = citizenshipStatus;
        this.streetAddress = streetAddress;
        this.city = city;
        this.state = state;
        this.zipCode = zipCode;
    }

    // Called by the service after a successful sign-in to remember when it happened.
    public void recordLogin(LocalDateTime when) { this.lastLoginAt = when; }
}

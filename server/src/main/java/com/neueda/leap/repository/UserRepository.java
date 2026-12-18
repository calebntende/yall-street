// REPOSITORY: database access for users. Spring JPA generates the queries from the method names.
package com.neueda.leap.repository;

import com.neueda.leap.model.User;
import com.neueda.leap.model.Role;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :userId")
    Optional<User> findByIdForUpdate(@Param("userId") Long userId);

    Optional<User> findByUsername(String username);
    Optional<User> findByUsernameAndRoleIn(String username, Collection<Role> roles);

    List<User> findByRoleInOrderByUsernameAsc(Collection<Role> roles);

    List<User> findTop10ByRoleInAndUsernameStartingWithIgnoreCaseOrderByUsernameAsc(
            Collection<Role> roles, String usernamePrefix);

    long countByRoleIn(Collection<Role> roles);

    long countByRoleInAndCreatedAtBefore(Collection<Role> roles, LocalDateTime createdAt);

    boolean existsByUsername(String username); // used to block duplicate usernames

    boolean existsByEmail(String email);       // used to block duplicate emails
}

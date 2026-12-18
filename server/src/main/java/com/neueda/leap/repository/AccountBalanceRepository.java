package com.neueda.leap.repository;

import com.neueda.leap.model.AccountBalance;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountBalanceRepository extends JpaRepository<AccountBalance, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select a from AccountBalance a where a.userId = :userId")
	Optional<AccountBalance> findByUserIdForUpdate(@Param("userId") Long userId);
}

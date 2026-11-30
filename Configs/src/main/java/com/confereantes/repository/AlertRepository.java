
package com.confereantes.repository;

import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.springframework.data.jpa.repository.JpaRepository;

import com.confereantes.model.Alert;

public interface AlertRepository extends JpaRepository<Alert, Long> {

    Optional<Alert> findByIdAndUserId(Long id, Long userId);

    @Query("select a.user.email from Alert a where a.id = :alertId")
    Optional<String> findUserEmailById(@Param("alertId") Long alertId);

}

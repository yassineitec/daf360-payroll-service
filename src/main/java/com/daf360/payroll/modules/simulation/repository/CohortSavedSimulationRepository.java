package com.daf360.payroll.modules.simulation.repository;

import com.daf360.payroll.modules.simulation.entity.CohortSavedSimulation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CohortSavedSimulationRepository extends JpaRepository<CohortSavedSimulation, Long> {

    List<CohortSavedSimulation> findAllByOrderByCreatedAtDesc();

    List<CohortSavedSimulation> findByPaysIdAndScopeKey(Long paysId, String scopeKey);
}

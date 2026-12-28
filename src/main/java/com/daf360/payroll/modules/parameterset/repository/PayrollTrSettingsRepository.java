package com.daf360.payroll.modules.parameterset.repository;

import com.daf360.payroll.modules.parameterset.entity.PayrollTrSettings;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface PayrollTrSettingsRepository extends JpaRepository<PayrollTrSettings, Long> {
    Optional<PayrollTrSettings> findByParameterSetId(Long parameterSetId);
}

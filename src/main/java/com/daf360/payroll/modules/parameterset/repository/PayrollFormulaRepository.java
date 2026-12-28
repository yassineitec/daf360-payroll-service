package com.daf360.payroll.modules.parameterset.repository;

import com.daf360.payroll.modules.parameterset.entity.PayrollFormula;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface PayrollFormulaRepository extends JpaRepository<PayrollFormula, Long> {
    List<PayrollFormula> findByParameterSetId(Long parameterSetId);
}

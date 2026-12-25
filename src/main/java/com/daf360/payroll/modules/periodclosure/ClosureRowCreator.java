package com.daf360.payroll.modules.periodclosure;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Inserts the OPEN closure row of a month in its OWN transaction. A unique-constraint race
 * (two callers creating the same month) only rolls back this inner transaction; the caller —
 * whose own transaction stays healthy — then re-reads the winner's row.
 */
@Component
public class ClosureRowCreator {

    private final PayrollPeriodClosureRepository closures;

    public ClosureRowCreator(PayrollPeriodClosureRepository closures) {
        this.closures = closures;
    }

    /** Creates and commits an OPEN row; throws DataIntegrityViolationException when it already exists. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long createOpen(Long paysId, int year, int month) {
        PayrollPeriodClosure c = new PayrollPeriodClosure();
        c.setPaysId(paysId);
        c.setPeriodYear(year);
        c.setPeriodMonth(month);
        return closures.saveAndFlush(c).getId();
    }
}

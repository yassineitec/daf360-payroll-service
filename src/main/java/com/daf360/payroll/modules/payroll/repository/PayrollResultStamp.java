package com.daf360.payroll.modules.payroll.repository;

import java.time.OffsetDateTime;

/** Light projection of a payroll result: just what is needed to pick the latest run per employee. */
public record PayrollResultStamp(Long employeeId, boolean convergenceOk, OffsetDateTime calculatedAt, Long id) {}

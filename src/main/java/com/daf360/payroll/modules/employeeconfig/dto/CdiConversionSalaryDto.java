package com.daf360.payroll.modules.employeeconfig.dto;

/**
 * @param status    SUBMITTED, PENDING_EXISTS (another change is waiting, left as is) or
 *                  NO_SALARY (no salary to change yet)
 * @param requestId the change waiting for approval; null with NO_SALARY
 */
public record CdiConversionSalaryDto(String status, Long requestId) {}

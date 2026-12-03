package com.daf360.payroll.modules.parameterset.service;

import java.util.List;
import java.util.Map;

/** Test-only bridge to the package-private IRPP scale reader of ParameterSetService. */
public final class ParameterSetServiceTestAccess {

    private ParameterSetServiceTestAccess() {}

    public static List<Map<String, String>> brackets(String json) {
        return ParameterSetService.brackets(json);
    }
}

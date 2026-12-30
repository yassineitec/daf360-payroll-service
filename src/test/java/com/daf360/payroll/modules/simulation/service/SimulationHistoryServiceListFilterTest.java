package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.modules.simulation.repository.SimulationResultRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.Arrays;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Filtre « Contrat » multi-sélection de la liste /payroll/simulator. */
class SimulationHistoryServiceListFilterTest {

    private final SimulationResultRepository repo = mock(SimulationResultRepository.class);
    private final SimulationHistoryService service = new SimulationHistoryService(
            repo, mock(UsersRefRepository.class), mock(UserContextService.class), mock(IndividualSimulationService.class));

    private void stubSearch() {
        when(repo.searchIndividual(any(), anyBoolean(), any(), any(), any(), any(), anyBoolean(), any(Pageable.class)))
                .thenReturn(Page.empty());
    }

    @Test
    void severalContractTypes_areSentAsInList() {
        stubSearch();
        service.list(179L, List.of("CDI", " CDD ", "CDI", ""), null, null, null, false, 0, 20, null);
        verify(repo).searchIndividual(eq(179L), eq(false), eq(List.of("CDI", "CDD")),
                isNull(), isNull(), isNull(), eq(false), any(Pageable.class));
        verify(repo).summarizeIndividual(eq(179L), eq(false), eq(List.of("CDI", "CDD")),
                isNull(), isNull(), isNull(), eq(false), any(), any());
    }

    @Test
    void noContractType_meansAll_withNeutralNonEmptyList() {
        stubSearch();
        service.list(179L, List.of(), null, null, null, false, 0, 20, null);
        verify(repo).searchIndividual(eq(179L), eq(true), eq(List.of("")),
                isNull(), isNull(), isNull(), eq(false), any(Pageable.class));
    }

    @Test
    void singleContractType_stillWorks() {
        stubSearch();
        service.list(179L, Arrays.asList("CIVP"), null, null, null, false, 0, 20, null);
        verify(repo).searchIndividual(eq(179L), eq(false), eq(List.of("CIVP")),
                isNull(), isNull(), isNull(), eq(false), any(Pageable.class));
    }
}

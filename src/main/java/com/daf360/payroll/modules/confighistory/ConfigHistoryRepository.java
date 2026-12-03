package com.daf360.payroll.modules.confighistory;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ConfigHistoryRepository extends JpaRepository<ConfigHistory, Long> {

    List<ConfigHistory> findByDomainAndEntityIdOrderByCreatedAtAscIdAsc(String domain, Long entityId);

    List<ConfigHistory> findTop1000ByDomainInOrderByCreatedAtDescIdDesc(java.util.Collection<String> domains);

    List<ConfigHistory> findTop1000ByDomainInAndPaysIdOrderByCreatedAtDescIdDesc(java.util.Collection<String> domains, Long paysId);
}

package io.github.joseferrao20.hookrelay.audit;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface AuditRepository
    extends JpaRepository<AuditEntry, UUID>, JpaSpecificationExecutor<AuditEntry> {}

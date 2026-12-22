package com.sableos.storage.knowledge;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** knowledge_bases 仓库。 */
public interface KnowledgeBaseRepository extends JpaRepository<KnowledgeBaseEntity, String> {

  Optional<KnowledgeBaseEntity> findByName(String name);
}

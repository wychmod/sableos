package com.sableos.storage.knowledge;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** knowledge_documents 仓库。 */
public interface KnowledgeDocumentRepository
    extends JpaRepository<KnowledgeDocumentEntity, String> {

  Optional<KnowledgeDocumentEntity> findByKbIdAndSha256(String kbId, String sha256);

  Optional<KnowledgeDocumentEntity> findByIdAndKbId(String id, String kbId);

  List<KnowledgeDocumentEntity> findByKbIdOrderByCreatedAtDesc(String kbId);

  void deleteByKbId(String kbId);
}

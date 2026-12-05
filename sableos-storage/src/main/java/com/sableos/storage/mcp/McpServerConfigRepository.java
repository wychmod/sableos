package com.sableos.storage.mcp;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** {@code mcp_server_configs} 表的 Spring Data JPA 仓库（028）。 */
public interface McpServerConfigRepository extends JpaRepository<McpServerConfigEntity, String> {

  List<McpServerConfigEntity> findAllByOrderByNameAsc();
}

package com.sableos.storage.checkpoint;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** {@code run_checkpoints} 仓储（057 / V22）。 */
public interface RunCheckpointRepository extends JpaRepository<RunCheckpointEntity, String> {

  /** 某运行的最新快照（按 {@code version} 倒序第一条）。 */
  Optional<RunCheckpointEntity> findFirstByRunIdOrderByVersionDesc(String runId);

  /** 某运行的全部快照（按 {@code version} 倒序），供对账与诊断。 */
  List<RunCheckpointEntity> findByRunIdOrderByVersionDesc(String runId);

  /** 某会话的全部快照（按创建时间倒序），调用方按 {@code runId} 去重到最新一条。 */
  List<RunCheckpointEntity> findBySessionIdOrderByCreatedAtDesc(String sessionId);
}

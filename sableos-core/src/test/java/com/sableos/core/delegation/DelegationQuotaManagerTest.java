package com.sableos.core.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.profile.Profile;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 023：工单数量配额与并发槽位（Semaphore + ReentrantLock，锁内零阻塞 IO）。 */
class DelegationQuotaManagerTest {

  private static final DelegationSettings SETTINGS =
      new DelegationSettings(true, 1, 2, 1, 1, 1024, false, false, 60_000L, false);

  @Test
  @DisplayName("工单数量配额：取全局上限与 Profile 收窄值的较小者")
  void workOrderQuotaUsesSmallerLimit() {
    MemoryWorkOrderStore store = new MemoryWorkOrderStore();
    Profile profile = profile(1);
    store.createOrGetExisting(order("wo-1"));

    assertThatThrownBy(
            () -> DelegationQuotaManager.requireWorkOrderQuota(store, profile, "run-a", SETTINGS))
        .isInstanceOf(DelegationConflictException.class)
        .extracting(error -> ((DelegationConflictException) error).reason())
        .isEqualTo(DelegationRejectionReason.QUOTA_EXCEEDED);

    Profile loose = profile(5);
    DelegationQuotaManager.requireWorkOrderQuota(store, loose, "run-a", SETTINGS);
  }

  @Test
  @DisplayName("并发槽位：第二个申请在等待窗口内拿不到即拒绝，释放后可再申请")
  void concurrencySlotRejectsWhenFull() throws Exception {
    DelegationQuotaManager manager = new DelegationQuotaManager(1, 1);
    CountDownLatch acquired = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicReference<Throwable> second = new AtomicReference<>();

    try (DelegationQuotaManager.Permit permit = manager.acquire("run-a", 5_000L)) {
      assertThat(permit).isNotNull();
      acquired.countDown();
      Thread contender =
          Thread.ofVirtual()
              .start(
                  () -> {
                    try (DelegationQuotaManager.Permit ignored = manager.acquire("run-a", 100L)) {
                      second.set(null);
                    } catch (Throwable error) {
                      second.set(error);
                    }
                  });
      contender.join(5_000);
      assertThat(second.get())
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).reason())
          .isEqualTo(DelegationRejectionReason.CONCURRENCY_LIMIT_EXCEEDED);
      release.countDown();
    }

    try (DelegationQuotaManager.Permit permit = manager.acquire("run-a", 1_000L)) {
      assertThat(permit).isNotNull();
    }
    assertThat(acquired.await(1, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  @DisplayName("槽位表按引用计数回收：全部释放后不留父运行条目")
  void slotsRecycledAfterRelease() {
    DelegationQuotaManager manager = new DelegationQuotaManager(2, 2);
    try (DelegationQuotaManager.Permit first = manager.acquire("run-a", 0L);
        DelegationQuotaManager.Permit second = manager.acquire("run-a", 0L)) {
      assertThat(manager.activeForParent("run-a")).isEqualTo(2);
    }
    assertThat(manager.activeForParent("run-a")).isZero();
  }

  private static Profile profile(Integer maxWorkOrders) {
    return new Profile(
        "agent",
        "测试",
        null,
        new Profile.ProviderRef("mock", "mock-model", null),
        List.of("read_file"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(5, 20),
        Profile.ToolDiscoveryConfig.DISABLED,
        new Profile.DelegationConfig(true, maxWorkOrders, true, Set.of("read_file"), List.of()));
  }

  private static WorkOrder order(String workOrderId) {
    return new WorkOrder(
        workOrderId,
        "run-a",
        "web:u:agent",
        "child-" + workOrderId,
        "child-session-" + workOrderId,
        "key-" + workOrderId,
        "fp",
        "agent",
        "agent",
        DelegationMode.SYNC,
        1,
        "u",
        "trace",
        "t",
        "{}",
        List.of(),
        null,
        1000L,
        WorkOrderStatus.RUNNING,
        null,
        null,
        0L,
        null,
        null,
        null,
        java.time.Instant.parse("2026-01-01T00:00:00Z"),
        null,
        null,
        java.time.Instant.parse("2026-01-01T00:00:00Z"));
  }
}

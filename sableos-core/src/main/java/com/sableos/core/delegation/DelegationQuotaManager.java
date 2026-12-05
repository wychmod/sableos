package com.sableos.core.delegation;

import com.sableos.core.profile.Profile;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 委派配额与并发槽位（FR-004）：单父运行工单数量上限 + 单父运行 / 全局并发槽位。
 *
 * <p>实现约束：只用 {@link Semaphore} 与 {@link ReentrantLock}，<b>锁内不做任何阻塞 IO 或等待</b>（JDK 21 虚拟线程在 {@code
 * synchronized} 里阻塞会被钉住载体线程，AGENTS.md §5.2）。父运行槽位表按引用计数回收，避免长生命周期进程内存泄漏。
 */
public final class DelegationQuotaManager {

  private final int maxConcurrentPerParent;
  private final Semaphore globalSlots;
  private final ConcurrentMap<String, ParentSlots> parents = new ConcurrentHashMap<>();
  private final ReentrantLock mapLock = new ReentrantLock();

  public DelegationQuotaManager(int maxConcurrentPerParent, int maxConcurrentGlobal) {
    this.maxConcurrentPerParent = Math.max(1, maxConcurrentPerParent);
    this.globalSlots = new Semaphore(Math.max(1, maxConcurrentGlobal));
  }

  /** 单父运行工单数量配额：取全局上限与 Profile 收窄值的较小者；幂等重放不计入（由调用方在去重后判定）。 */
  public static void requireWorkOrderQuota(
      WorkOrderStore store, Profile parent, String parentRunId, DelegationSettings settings) {
    int limit = settings.maxWorkOrdersPerRun();
    Integer profileLimit = parent.delegation().maxWorkOrders();
    if (profileLimit != null && profileLimit > 0) {
      limit = Math.min(limit, profileLimit);
    }
    if (store.countActiveByParentRunId(parentRunId) >= limit) {
      throw new DelegationConflictException(
          DelegationRejectionReason.QUOTA_EXCEEDED, "单父运行工单数量已达上限：" + limit);
    }
  }

  /**
   * 申请一个并发槽位。等待上限由调用方按父运行剩余预算给出，超时即拒绝（不创建子运行、不产生额外执行）。
   *
   * @param parentRunId 父运行
   * @param maxWaitMs 最多等待毫秒；<= 0 表示不等待
   * @return 槽位许可；必须 close
   * @throws DelegationConflictException 并发槽位不足
   */
  public Permit acquire(String parentRunId, long maxWaitMs) {
    ParentSlots slots = retain(parentRunId);
    boolean global = false;
    boolean parent = false;
    try {
      global = await(globalSlots, maxWaitMs);
      if (!global) {
        throw new DelegationConflictException(
            DelegationRejectionReason.CONCURRENCY_LIMIT_EXCEEDED, "实例级并发子工单槽位已满");
      }
      parent = await(slots.semaphore, maxWaitMs);
      if (!parent) {
        throw new DelegationConflictException(
            DelegationRejectionReason.CONCURRENCY_LIMIT_EXCEEDED, "单父运行并发子工单槽位已满");
      }
      return new Permit(this, parentRunId, slots);
    } catch (RuntimeException error) {
      if (parent) {
        slots.semaphore.release();
      }
      if (global) {
        globalSlots.release();
      }
      release(parentRunId, slots);
      throw error;
    }
  }

  private static boolean await(Semaphore semaphore, long maxWaitMs) {
    try {
      if (maxWaitMs <= 0L) {
        return semaphore.tryAcquire();
      }
      return semaphore.tryAcquire(maxWaitMs, TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private ParentSlots retain(String parentRunId) {
    mapLock.lock();
    try {
      ParentSlots slots =
          parents.computeIfAbsent(parentRunId, id -> new ParentSlots(maxConcurrentPerParent));
      slots.refCount++;
      return slots;
    } finally {
      mapLock.unlock();
    }
  }

  private void release(String parentRunId, ParentSlots slots) {
    mapLock.lock();
    try {
      slots.refCount--;
      if (slots.refCount <= 0) {
        parents.remove(parentRunId, slots);
      }
    } finally {
      mapLock.unlock();
    }
  }

  /** 当前单父运行活跃子工单数（测试与可观测性用）。 */
  public int activeForParent(String parentRunId) {
    ParentSlots slots = parents.get(parentRunId);
    if (slots == null) {
      return 0;
    }
    return maxConcurrentPerParent - slots.semaphore.availablePermits();
  }

  /** 一次槽位占用。 */
  public static final class Permit implements AutoCloseable {

    private final DelegationQuotaManager owner;
    private final String parentRunId;
    private final ParentSlots slots;
    private boolean closed;

    private Permit(DelegationQuotaManager owner, String parentRunId, ParentSlots slots) {
      this.owner = owner;
      this.parentRunId = parentRunId;
      this.slots = slots;
    }

    @Override
    public void close() {
      if (closed) {
        return;
      }
      closed = true;
      slots.semaphore.release();
      owner.globalSlots.release();
      owner.release(parentRunId, slots);
    }
  }

  private static final class ParentSlots {
    private final Semaphore semaphore;
    private int refCount;

    private ParentSlots(int permits) {
      this.semaphore = new Semaphore(Math.max(1, permits));
    }
  }
}

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.pool

import scala.concurrent.duration.*

import ldbc.sql.Connection

import ldbc.effect.Resource
import ldbc.fx.{ Fx, Ref }
import ldbc.fx.concurrentFx
import ldbc.fx.syntax.*
import ldbc.fx.FxSuite

class ConnectionOwnershipTest extends FxSuite:

  private def withPool[A](config: ConnectionPoolConfig)(
    f: (PooledDataSource[Fx], Ref[List[MockConnection]], PoolMetricsTracker[Fx]) => Fx[A]
  ): Fx[A] =
    for
      created <- Ref.of(List.empty[MockConnection])
      tracker <- PoolMetricsTracker.inMemory[Fx]
      create = Resource.make(MockConnection().flatTap(c => created.update(_ :+ c)).map(c => (c: Connection[Fx])))(
                 _.close()
               )
      result <- PooledDataSource.fromConfig(config, create, metricsTracker = Some(tracker)).use(f(_, created, tracker))
    yield result

  private def eventually(check: Fx[Boolean], attempts: Int = 50): Fx[Boolean] =
    check.flatMap { ok =>
      if ok || attempts <= 1 then Fx.pure(ok) else Fx.sleep(20.millis) *> eventually(check, attempts - 1)
    }

  test("removing the same connection twice cleans it up only once") {
    withPool(ConnectionPoolConfig(minConnections = 1, maxConnections = 1, adaptiveSizing = false)) {
      (pool, created, tracker) =>
        for
          pooled   <- pool.poolState.get.map(_.connections.head)
          _        <- pool.removeConnection(pooled)
          _        <- pool.removeConnection(pooled)
          conns    <- created.get
          _        <- eventually(conns.head.closeCount.get.map(_ >= 1))
          _        <- Fx.sleep(100.millis)
          closes   <- conns.head.closeCount.get
          metrics  <- tracker.getMetrics
        yield assertEquals((closes, metrics.totalRemovals), (1, 1L))
    }
  }

  test("HouseKeeper does not remove a connection that a borrower holds") {
    val config = ConnectionPoolConfig(
      minConnections      = 0,
      maxConnections      = 1,
      idleTimeout         = 50.millis,
      maintenanceInterval = 10.millis,
      adaptiveSizing      = false
    )
    withPool(config) { (pool, created, tracker) =>
      pool.use { _ =>
        for
          pooled  <- pool.poolState.get.map(_.connections.head)
          _       <- pooled.lastUsedAt.set(0L)
          _       <- pool.poolState.update(s => s.copy(idleConnections = s.idleConnections + pooled.id))
          _       <- Fx.sleep(300.millis)
          conns   <- created.get
          closes  <- conns.head.closeCount.get
          metrics <- tracker.getMetrics
        yield assertEquals((closes, metrics.totalRemovals), (0, 0L))
      }
    }
  }

  test("removing the same connection from several fibers at once cleans it up only once") {
    val attempt =
      withPool(ConnectionPoolConfig(minConnections = 1, maxConnections = 1, adaptiveSizing = false)) {
        (pool, created, tracker) =>
          for
            pooled  <- pool.poolState.get.map(_.connections.head)
            f1      <- pool.removeConnection(pooled).start
            f2      <- pool.removeConnection(pooled).start
            f3      <- pool.removeConnection(pooled).start
            f4      <- pool.removeConnection(pooled).start
            _       <- f1.joinWithNever *> f2.joinWithNever *> f3.joinWithNever *> f4.joinWithNever
            conns   <- created.get
            _       <- eventually(conns.head.closeCount.get.map(_ >= 1))
            _       <- Fx.sleep(50.millis)
            closes  <- conns.head.closeCount.get
            metrics <- tracker.getMetrics
          yield (closes, metrics.totalRemovals)
      }
    (1 to 20).toList
      .foldLeft(Fx.pure(List.empty[(Int, Long)]))((acc, _) => acc.flatMap(results => attempt.map(results :+ _)))
      .map(results => assertEquals(results.distinct, List((1, 1L))))
  }

  test("HouseKeeper removes an idle connection that nobody holds") {
    val config = ConnectionPoolConfig(
      minConnections      = 0,
      maxConnections      = 1,
      idleTimeout         = 50.millis,
      maintenanceInterval = 10.millis,
      adaptiveSizing      = false
    )
    withPool(config) { (pool, created, tracker) =>
      for
        _       <- pool.use(_ => Fx.unit)
        pooled  <- pool.poolState.get.map(_.connections.head)
        _       <- pooled.lastUsedAt.set(0L)
        removed <- eventually(tracker.getMetrics.map(_.totalRemovals == 1L))
        conns   <- created.get
        closed  <- eventually(conns.head.closeCount.get.map(_ == 1))
      yield assert(removed && closed, "HouseKeeper never removed the idle connection")
    }
  }

  test("returning a connection after the pool was closed cleans it up only once") {
    for
      created <- Ref.of(List.empty[MockConnection])
      create = Resource.make(MockConnection().flatTap(c => created.update(_ :+ c)).map(c => (c: Connection[Fx])))(
                 _.close()
               )
      allocated <- PooledDataSource
                     .fromConfig(ConnectionPoolConfig(minConnections = 1, maxConnections = 1, adaptiveSizing = false), create)
                     .allocatedCase
      (pool, closePool) = allocated
      borrowed <- pool.getConnection
      (_, giveBack) = borrowed
      _      <- closePool
      _      <- giveBack
      _      <- Fx.sleep(200.millis)
      conns  <- created.get
      closes <- conns.head.closeCount.get
    yield assertEquals(closes, 1)
  }

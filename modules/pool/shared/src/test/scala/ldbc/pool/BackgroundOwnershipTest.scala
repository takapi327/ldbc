/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.pool

import scala.concurrent.duration.*

import ldbc.effect.{ Fiber, Ref }
import ldbc.fx.concurrentFx
import ldbc.fx.Fx
import ldbc.fx.FxSuite

class BackgroundOwnershipTest extends FxSuite:

  private final case class Fixture(
    pool:    MockPool,
    pooled:  PooledConnection[Fx],
    conn:    MockConnection,
    removed: Ref[Fx, List[String]]
  )

  private def fixture(
    bagState:        Int,
    connectionState: ConnectionState = ConnectionState.Idle,
    createdAt:       Long            = System.currentTimeMillis(),
    lastValidatedAt: Long            = System.currentTimeMillis(),
    config:          ConnectionPoolConfig = ConnectionPoolConfig(minConnections = 0, maxConnections = 5),
    lowUtilization:  Boolean = false
  ): Fx[Fixture] =
    for
      tracker          <- PoolMetricsTracker.inMemory[Fx]
      conn             <- MockConnection()
      stateRef         <- Ref.of(connectionState)
      lastUsedRef      <- Ref.of(System.currentTimeMillis())
      useCountRef      <- Ref.of(0L)
      lastValidatedRef <- Ref.of(lastValidatedAt)
      leakDetectionRef <- Ref.of(Option.empty[Fiber[Fx, Unit]])
      bagStateRef      <- Ref.of(bagState)
      pooled = PooledConnection[Fx](
                 id              = "conn-1",
                 connection      = conn,
                 finalizer       = Fx.unit,
                 state           = stateRef,
                 createdAt       = createdAt,
                 lastUsedAt      = lastUsedRef,
                 useCount        = useCountRef,
                 lastValidatedAt = lastValidatedRef,
                 leakDetection   = leakDetectionRef,
                 bagState        = bagStateRef
               )
      poolState <- Ref.of(
                     PoolState[Fx](
                       connections     = Vector(pooled),
                       idleConnections = Set(pooled.id),
                       creating        = 0,
                       metrics         = PoolMetrics.empty,
                       closed          = false
                     )
                   )
      removed <- Ref.of(List.empty[String])
      status = if lowUtilization then Some(Fx.pure(PoolStatus(total = 3, active = 0, idle = 3, waiting = 0))) else None
      pool   = new MockPool(
               poolState,
               tracker,
               PoolLogger.noop[Fx],
               config       = config,
               statusEffect = status,
               validateFn   = _.isValid(1),
               removeFn     = p => removed.update(_ :+ p.id)
             )
    yield Fixture(pool, pooled, conn, removed)

  private val maintenance = ConnectionPoolConfig(
    minConnections      = 0,
    maxConnections      = 5,
    maintenanceInterval = 20.millis,
    maxLifetime         = 30.minutes
  )

  private def runHouseKeeper(f: Fixture): Fx[Unit] =
    HouseKeeper[Fx](maintenance, f.pool.metricsTracker).start(f.pool).use(_ => Fx.sleep(300.millis))

  private def runKeepalive(f: Fixture): Fx[Unit] =
    KeepaliveExecutor[Fx](50.millis, f.pool.metricsTracker).start(f.pool).use(_ => Fx.sleep(300.millis))

  private def runAdaptiveSizer(f: Fixture): Fx[Unit] =
    AdaptivePoolSizer[Fx](
      ConnectionPoolConfig(minConnections = 0, maxConnections = 5, adaptiveSizing = true, adaptiveInterval = 20.millis),
      f.pool.metricsTracker
    ).start(f.pool).use(_ => Fx.sleep(500.millis))

  test("KeepaliveExecutor does not validate a connection that a borrower holds") {
    for
      f           <- fixture(BagEntry.STATE_IN_USE)
      _           <- runKeepalive(f)
      validations <- f.conn.validationCount.get
      removed     <- f.removed.get
      bagState    <- f.pooled.getState
    yield assertEquals((validations, removed, bagState), (0, Nil, BagEntry.STATE_IN_USE))
  }

  test("KeepaliveExecutor gives a validated connection back to borrowers") {
    for
      f           <- fixture(BagEntry.STATE_NOT_IN_USE)
      _           <- runKeepalive(f)
      validations <- f.conn.validationCount.get
      bagState    <- f.pooled.getState
      state       <- f.pooled.state.get
      idle        <- f.pool.poolState.get.map(_.idleConnections)
    yield
      assert(validations >= 2, s"the connection was validated $validations times")
      assertEquals((bagState, state, idle), (BagEntry.STATE_NOT_IN_USE, ConnectionState.Idle, Set("conn-1")))
  }

  test("HouseKeeper does not remove an expired connection that a borrower holds") {
    for
      f        <- fixture(BagEntry.STATE_IN_USE, createdAt = 0L)
      _        <- runHouseKeeper(f)
      removed  <- f.removed.get
      bagState <- f.pooled.getState
    yield assertEquals((removed, bagState), (Nil, BagEntry.STATE_IN_USE))
  }

  test("HouseKeeper marks an expired connection in use for removal after use") {
    for
      f       <- fixture(BagEntry.STATE_IN_USE, connectionState = ConnectionState.InUse, createdAt = 0L)
      _       <- runHouseKeeper(f)
      removed <- f.removed.get
      state   <- f.pooled.state.get
    yield assertEquals((removed, state), (Nil, ConnectionState.Removed))
  }

  test("HouseKeeper removes an expired connection that nobody holds") {
    for
      f       <- fixture(BagEntry.STATE_NOT_IN_USE, createdAt = 0L)
      _       <- runHouseKeeper(f)
      removed <- f.removed.get
    yield assertEquals(removed, List("conn-1"))
  }

  test("HouseKeeper does not validate a connection that a borrower holds") {
    for
      f           <- fixture(BagEntry.STATE_IN_USE, lastValidatedAt = 0L)
      _           <- runHouseKeeper(f)
      validations <- f.conn.validationCount.get
      bagState    <- f.pooled.getState
    yield assertEquals((validations, bagState), (0, BagEntry.STATE_IN_USE))
  }

  test("HouseKeeper gives a validated connection back to borrowers") {
    for
      f           <- fixture(BagEntry.STATE_NOT_IN_USE, lastValidatedAt = 0L)
      _           <- runHouseKeeper(f)
      validations <- f.conn.validationCount.get
      bagState    <- f.pooled.getState
    yield
      assert(validations >= 1, s"the connection was validated $validations times")
      assertEquals(bagState, BagEntry.STATE_NOT_IN_USE)
  }

  test("AdaptivePoolSizer does not shrink away a connection that a borrower holds") {
    for
      f        <- fixture(BagEntry.STATE_IN_USE, lowUtilization = true)
      _        <- runAdaptiveSizer(f)
      removed  <- f.removed.get
      bagState <- f.pooled.getState
    yield assertEquals((removed, bagState), (Nil, BagEntry.STATE_IN_USE))
  }

  test("AdaptivePoolSizer shrinks away a connection that nobody holds") {
    for
      f       <- fixture(BagEntry.STATE_NOT_IN_USE, lowUtilization = true)
      _       <- runAdaptiveSizer(f)
      removed <- f.removed.get
    yield assertEquals(removed, List("conn-1"))
  }

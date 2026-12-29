/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.pool

import scala.concurrent.duration.*

import cats.effect.*

import ldbc.connector.*

import MockPoolSupport.*

class BackgroundOwnershipTest extends FTestPlatform:

  private final case class Fixture(
    pool:        MockPooledDataSource[IO],
    pooled:      PooledConnection[IO],
    validations: Ref[IO, Int],
    removed:     Ref[IO, List[String]],
    tracker:     PoolMetricsTracker[IO]
  )

  private def fixture(
    bagState:        Int,
    connectionState: ConnectionState = ConnectionState.Idle,
    createdAt:       Option[Long] = None,
    lastValidatedAt: Option[Long] = None
  ): IO[Fixture] =
    for
      tracker     <- PoolMetricsTracker.inMemory[IO]
      validations <- Ref[IO].of(0)
      now         <- IO.realTime.map(_.toMillis)
      pooled      <- createPooledConnection[IO](
                  "conn-1",
                  createMockConnection[IO](validations),
                  createdAt.getOrElse(now),
                  now
                )
      _         <- pooled.setState(bagState)
      _         <- pooled.state.set(connectionState)
      _         <- pooled.lastValidatedAt.set(lastValidatedAt.getOrElse(now))
      poolState <- Ref[IO].of(PoolState.empty[IO].copy(connections = Vector(pooled), idleConnections = Set(pooled.id)))
      removed   <- Ref[IO].of(List.empty[String])
      pool = new MockPooledDataSource[IO](
               tracker,
               poolState,
               _.isValid(1),
               Some(p => removed.update(_ :+ p.id))
             )
    yield Fixture(pool, pooled, validations, removed, tracker)

  private val maintenance = MySQLConfig.default
    .setMinConnections(0)
    .setMaxConnections(5)
    .setMaintenanceInterval(20.millis)
    .setMaxLifetime(30.minutes)

  private def runHouseKeeper(f: Fixture): IO[Unit] =
    HouseKeeper.fromAsync[IO](maintenance, f.tracker).start(f.pool).use(_ => IO.sleep(300.millis))

  private def runKeepalive(f: Fixture): IO[Unit] =
    KeepaliveExecutor.fromAsync[IO](50.millis, f.tracker).start(f.pool).use(_ => IO.sleep(300.millis))

  private def runAdaptiveSizer(f: Fixture): IO[Unit] =
    AdaptivePoolSizer
      .fromAsync[IO](
        MySQLConfig.default
          .setMinConnections(0)
          .setMaxConnections(5)
          .setAdaptiveSizing(true)
          .setAdaptiveInterval(20.millis),
        f.tracker
      )
      .start(f.pool)
      .use(_ => IO.sleep(500.millis))

  test("KeepaliveExecutor does not validate a connection that a borrower holds") {
    for
      f           <- fixture(BagEntry.STATE_IN_USE)
      _           <- runKeepalive(f)
      validations <- f.validations.get
      removed     <- f.removed.get
      bagState    <- f.pooled.getState
    yield assertEquals((validations, removed, bagState), (0, Nil, BagEntry.STATE_IN_USE))
  }

  test("KeepaliveExecutor gives a validated connection back to borrowers") {
    for
      f           <- fixture(BagEntry.STATE_NOT_IN_USE)
      _           <- runKeepalive(f)
      validations <- f.validations.get
      bagState    <- f.pooled.getState
      state       <- f.pooled.state.get
      idle        <- f.pool.poolState.get.map(_.idleConnections)
    yield
      assert(validations >= 2, s"the connection was validated $validations times")
      assertEquals((bagState, state, idle), (BagEntry.STATE_NOT_IN_USE, ConnectionState.Idle, Set("conn-1")))
  }

  test("HouseKeeper does not remove an expired connection that a borrower holds") {
    for
      f        <- fixture(BagEntry.STATE_IN_USE, createdAt = Some(0L))
      _        <- runHouseKeeper(f)
      removed  <- f.removed.get
      bagState <- f.pooled.getState
    yield assertEquals((removed, bagState), (Nil, BagEntry.STATE_IN_USE))
  }

  test("HouseKeeper marks an expired connection in use for removal after use") {
    for
      f       <- fixture(BagEntry.STATE_IN_USE, connectionState = ConnectionState.InUse, createdAt = Some(0L))
      _       <- runHouseKeeper(f)
      removed <- f.removed.get
      state   <- f.pooled.state.get
    yield assertEquals((removed, state), (Nil, ConnectionState.Removed))
  }

  test("HouseKeeper removes an expired connection that nobody holds") {
    for
      f       <- fixture(BagEntry.STATE_NOT_IN_USE, createdAt = Some(0L))
      _       <- runHouseKeeper(f)
      removed <- f.removed.get
    yield assertEquals(removed, List("conn-1"))
  }

  test("HouseKeeper does not validate a connection that a borrower holds") {
    for
      f           <- fixture(BagEntry.STATE_IN_USE, lastValidatedAt = Some(0L))
      _           <- runHouseKeeper(f)
      validations <- f.validations.get
      bagState    <- f.pooled.getState
    yield assertEquals((validations, bagState), (0, BagEntry.STATE_IN_USE))
  }

  test("HouseKeeper gives a validated connection back to borrowers") {
    for
      f           <- fixture(BagEntry.STATE_NOT_IN_USE, lastValidatedAt = Some(0L))
      _           <- runHouseKeeper(f)
      validations <- f.validations.get
      bagState    <- f.pooled.getState
    yield
      assert(validations >= 1, s"the connection was validated $validations times")
      assertEquals(bagState, BagEntry.STATE_NOT_IN_USE)
  }

  test("AdaptivePoolSizer does not shrink away a connection that a borrower holds") {
    for
      f        <- fixture(BagEntry.STATE_IN_USE)
      _        <- runAdaptiveSizer(f)
      removed  <- f.removed.get
      bagState <- f.pooled.getState
    yield assertEquals((removed, bagState), (Nil, BagEntry.STATE_IN_USE))
  }

  test("AdaptivePoolSizer shrinks away a connection that nobody holds") {
    for
      f       <- fixture(BagEntry.STATE_NOT_IN_USE)
      _       <- runAdaptiveSizer(f)
      removed <- f.removed.get
    yield assertEquals(removed, List("conn-1"))
  }

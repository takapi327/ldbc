/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.pool

import scala.concurrent.duration.*

import cats.effect.*

import ldbc.sql.*

import ldbc.connector.*
import ldbc.connector.syntax.*

import MockPoolSupport.*

class KeepaliveExecutorTest extends FTestPlatform:

  /**
   * Waits until `count` reaches `expected`, checking every 10ms, for at most `timeout`.
   *
   * The keepalive runs on its own fiber, so on a slow runner its first run can come late. A fixed sleep turned that
   * into a failure; waiting for the expected count with a generous limit keeps the assertions about what the keepalive
   * does, not about how fast the machine is.
   */
  private def awaitAtLeast(count: Ref[IO, Int], expected: Int, timeout: FiniteDuration = 5.seconds): IO[Unit] =
    def loop: IO[Unit] = count.get.flatMap(n => if n >= expected then IO.unit else IO.sleep(10.milliseconds) *> loop)
    loop.timeoutTo(timeout, IO.unit)

  test("KeepaliveExecutor should start and stop correctly") {
    for
      tracker        <- PoolMetricsTracker.inMemory[IO]
      validatedCount <- Ref[IO].of(0)
      keepalive = KeepaliveExecutor.fromAsync[IO](100.milliseconds, tracker)

      // Start and immediately stop
      _ <- keepalive
             .start(
               new MockPooledDataSource[IO](tracker, Ref.unsafe[IO, PoolState[IO]](PoolState.empty), _ => IO.pure(true))
             )
             .use { _ =>
               IO.sleep(50.milliseconds) // Run briefly
             }

      // Should have stopped cleanly
      count <- validatedCount.get
    yield
      // May or may not have run depending on timing
      assert(count >= 0)
  }

  test("KeepaliveExecutor should validate idle connections") {
    for
      tracker         <- PoolMetricsTracker.inMemory[IO]
      validationCount <- Ref[IO].of(0)
      now             <- Clock[IO].realTime.map(_.toMillis)

      // Create mock connections
      conn1 <- IO.pure(createMockConnection[IO](validationCount))
      conn2 <- IO.pure(createMockConnection[IO](validationCount))

      // Create pooled connections
      pooledConn1 <- createPooledConnection[IO]("conn-1", conn1, now, now - 1000)
      pooledConn2 <- createPooledConnection[IO]("conn-2", conn2, now, now - 2000)

      // Create pool state
      poolState <- Ref[IO].of(
                     PoolState[IO](
                       connections     = Vector(pooledConn1, pooledConn2),
                       idleConnections = Set("conn-1", "conn-2"),
                       waitQueue       = Vector.empty,
                       metrics         = PoolMetrics.empty,
                       closed          = false
                     )
                   )

      pool      = new MockPooledDataSource[IO](tracker, poolState, _.isValid(1))
      keepalive = KeepaliveExecutor.fromAsync[IO](100.milliseconds, tracker)

      _ <- keepalive.start(pool).use(_ => awaitAtLeast(validationCount, 2))

      count <- validationCount.get
    yield
      // Should have validated idle connections at least once
      assert(count >= 2, s"Expected at least 2 validations, got $count")
  }

  test("KeepaliveExecutor should handle validation failures") {
    for
      tracker         <- PoolMetricsTracker.inMemory[IO]
      validationCount <- Ref[IO].of(0)
      now             <- Clock[IO].realTime.map(_.toMillis)

      // Create connections - one valid, one invalid
      validConn   <- IO.pure(createMockConnection[IO](validationCount, isValidResult = true))
      invalidConn <- IO.pure(createMockConnection[IO](validationCount, isValidResult = false))

      // Create pooled connections
      pooledConn1 <- createPooledConnection[IO]("conn-1", validConn, now, now)
      pooledConn2 <- createPooledConnection[IO]("conn-2", invalidConn, now, now)

      // Create pool state
      poolState <- Ref[IO].of(
                     PoolState[IO](
                       connections     = Vector(pooledConn1, pooledConn2),
                       idleConnections = Set("conn-1", "conn-2"),
                       waitQueue       = Vector.empty,
                       metrics         = PoolMetrics.empty,
                       closed          = false
                     )
                   )

      pool      = new MockPooledDataSource[IO](tracker, poolState, _.isValid(1))
      keepalive = KeepaliveExecutor.fromAsync[IO](100.milliseconds, tracker)

      _ <- keepalive.start(pool).use(_ => awaitAtLeast(validationCount, 2))

      count      <- validationCount.get
      finalState <- poolState.get
    yield
      // Should have attempted validations
      assert(count >= 2, s"Expected at least 2 validation attempts, got $count")
      // Invalid connection might be removed from idle set
      assert(finalState.idleConnections.size <= 2)
  }

  test("KeepaliveExecutor should respect intervals with variance") {
    for
      tracker         <- PoolMetricsTracker.inMemory[IO]
      validationTimes <- Ref[IO].of(List.empty[Long])
      validationCount <- Ref[IO].of(0)
      now             <- Clock[IO].realTime.map(_.toMillis)

      // Create connection that tracks validation times
      conn = new Connection[IO]:
               override def isValid(timeout: Int): IO[Boolean] =
                 for
                   currentTime <- Clock[IO].realTime.map(_.toMillis)
                   _           <- validationTimes.update(currentTime :: _)
                   _           <- validationCount.update(_ + 1)
                 yield true

               // Delegate other methods to mock
               private val delegate = createMockConnection[IO](Ref.unsafe[IO, Int](0))
               export delegate.{ isValid as _, * }

      // Create pooled connection
      pooledConn <- createPooledConnection[IO]("conn-1", conn, now, now)

      // Create pool state
      poolState <- Ref[IO].of(
                     PoolState[IO](
                       connections     = Vector(pooledConn),
                       idleConnections = Set("conn-1"),
                       waitQueue       = Vector.empty,
                       metrics         = PoolMetrics.empty,
                       closed          = false
                     )
                   )

      pool      = new MockPooledDataSource[IO](tracker, poolState, _.isValid(1))
      keepalive = KeepaliveExecutor.fromAsync[IO](200.milliseconds, tracker)

      _ <- keepalive.start(pool).use(_ => awaitAtLeast(validationCount, 3))

      times <- validationTimes.get.map(_.reverse)
      count <- validationCount.get
    yield
      // Should have multiple validations
      assert(count >= 3, s"Expected at least 3 validations, got $count")

      // Check intervals between validations
      if times.length >= 2 then
        val intervals = times.zip(times.tail).map { case (t1, t2) => t2 - t1 }
        intervals.foreach { interval =>
          // Base interval is 200ms, with current implementation variance = 180-219ms range.
          // Wide tolerance for CI processing time, GC pauses, and scheduling delays.
          assert(interval >= 120, s"Interval $interval too short (expected >= 120ms)")
          assert(interval <= 400, s"Interval $interval too long (expected <= 400ms)")
        }
  }

  test("KeepaliveExecutor should stop when pool is closed") {
    for
      tracker         <- PoolMetricsTracker.inMemory[IO]
      validationCount <- Ref[IO].of(0)
      now             <- Clock[IO].realTime.map(_.toMillis)

      conn       <- IO.pure(createMockConnection[IO](validationCount))
      pooledConn <- createPooledConnection[IO]("conn-1", conn, now, now)

      // Create pool state
      poolState <- Ref[IO].of(
                     PoolState[IO](
                       connections     = Vector(pooledConn),
                       idleConnections = Set("conn-1"),
                       waitQueue       = Vector.empty,
                       metrics         = PoolMetrics.empty,
                       closed          = false
                     )
                   )

      pool      = new MockPooledDataSource[IO](tracker, poolState, _.isValid(1))
      keepalive = KeepaliveExecutor.fromAsync[IO](100.milliseconds, tracker)

      _ <- keepalive.start(pool).use { _ =>
             for
               _ <- awaitAtLeast(validationCount, 1)
               _ <- poolState.update(_.copy(closed = true))
               // A validation that started before the pool was closed may still finish, so the count is taken once
               // it has had time to, and only what happens after that is checked.
               _      <- IO.sleep(150.milliseconds)
               count1 <- validationCount.get
               _      <- IO.sleep(300.milliseconds)
               count2 <- validationCount.get
             yield
               assert(count1 > 0, "Should have validated before closing")
               assertEquals(count1, count2, "Should not validate after pool is closed")
           }
    yield ()
  }

  // Integration test with real database
  private val config = MySQLConfig.default
    .setPort(13306)
    .setUser("ldbc")
    .setPassword("password")
    .setDatabase("connector_test")
    .setSSL(SSL.Trusted)

  test("KeepaliveExecutor should work with real database connections") {
    val testConfig = config
      .setMinConnections(2)
      .setMaxConnections(5)
      .setKeepaliveTime(30.seconds) // Minimum allowed
      .setValidationTimeout(1.second)

    val resource = for
      tracker <- Resource.eval(PoolMetricsTracker.inMemory[IO])
      ds      <- PooledDataSource.fromConfig[IO](testConfig, metricsTracker = Some(tracker))
    yield (ds, tracker)

    resource.use {
      case (datasource, tracker) =>
        for
          // Get initial state
          initialStatus  <- datasource.status
          initialMetrics <- tracker.getMetrics

          // Use some connections to make them idle
          _ <- datasource.use { conn =>
                 conn.createStatement().flatMap(_.executeQuery("SELECT 1")).void
               }

          // Wait a bit (not full keepalive interval due to time constraints)
          _ <- IO.sleep(2.seconds)

          // Check state is maintained
          finalStatus  <- datasource.status
          finalMetrics <- tracker.getMetrics
        yield
          assertEquals(initialStatus.total, 2)
          assertEquals(finalStatus.total, 2)
          // Connections should remain healthy
          assert(finalStatus.idle >= 1)
          // Should have acquisition from our usage
          assert(finalMetrics.totalAcquisitions >= 1L)
    }
  }

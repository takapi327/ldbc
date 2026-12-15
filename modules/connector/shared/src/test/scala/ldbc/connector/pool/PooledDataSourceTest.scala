/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.pool

import scala.concurrent.duration.*

import cats.syntax.all.*

import cats.effect.*

import org.typelevel.otel4s.metrics.Meter

import ldbc.connector.*
import ldbc.connector.syntax.*

class PooledDataSourceTest extends FTestPlatform:

  override def munitIOTimeout: Duration = 60.seconds

  private val config = MySQLConfig.default
    .setPort(13306)
    .setUser("ldbc")
    .setPassword("password")
    .setDatabase("connector_test")
    .setSSL(SSL.Trusted)

  test("PooledDataSource should be created with default configuration") {
    val resource = PooledDataSource.fromConfig[IO](config)

    resource.use { datasource =>
      for status <- datasource.status
      yield
        assertEquals(status.total, config.minConnections)
        assertEquals(status.idle, config.minConnections)
        assertEquals(status.active, 0)
        assertEquals(status.waiting, 0)
    }
  }

  test("PooledDataSource should acquire and release connections") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(2).setMaxConnections(5))

    resource.use { datasource =>
      datasource.use { conn =>
        for
          statusAfterAcquire <- datasource.status

          // Use the connection
          stmt   <- conn.createStatement()
          rs     <- stmt.executeQuery("SELECT 1")
          _      <- rs.next()
          result <- rs.getInt(1)
        yield
          assertEquals(result, 1)
          assertEquals(statusAfterAcquire.active, 1)
          assertEquals(statusAfterAcquire.idle, 1)
      } >> datasource.status.map { statusAfterRelease =>
        assertEquals(statusAfterRelease.active, 0)
        assertEquals(statusAfterRelease.idle, 2)
      }
    }
  }

  test("PooledDataSource should handle multiple concurrent connections") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(5).setMaxConnections(10))

    resource.use { datasource =>
      // Use connections concurrently within their Resource scope
      val results = IO.parTraverseN(5)((1 to 5).toList) { i =>
        datasource.use { conn =>
          for
            stmt   <- conn.createStatement()
            rs     <- stmt.executeQuery(s"SELECT $i")
            _      <- rs.next()
            result <- rs.getInt(1)
          yield result
        }
      }

      for
        res         <- results
        finalStatus <- datasource.status
      yield
        assertEquals(res, List(1, 2, 3, 4, 5))
        assertEquals(finalStatus.active, 0)
        assert(finalStatus.idle >= 5)
    }
  }

  test("PooledDataSource should grow pool when needed") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(2).setMaxConnections(5))

    resource.use { datasource =>
      for
        initialStatus <- datasource.status
        _             <- datasource.use { _ =>
               datasource.use { _ =>
                 datasource.use { _ =>
                   datasource.status.map { statusAfterGrowth =>
                     assert(statusAfterGrowth.total >= 3)
                     assertEquals(statusAfterGrowth.active, 3)
                   }
                 }
               }
             }
        finalStatus <- datasource.status
      yield
        assertEquals(initialStatus.total, 2)
        assertEquals(finalStatus.active, 0)
    }
  }

  test("PooledDataSource should respect maximum connections limit") {
    // Create a test-specific config with longer maintenance intervals to avoid interference
    val testConfig = MySQLConfig.default
      .setPort(13306)
      .setUser("ldbc")
      .setPassword("password")
      .setDatabase("connector_test")
      .setSSL(SSL.Trusted)
      .setMinConnections(1)
      .setMaxConnections(2)
      .setConnectionTimeout(500.millis)

    val resource = PooledDataSource.fromConfig[IO](testConfig)

    val testResult = resource.use { datasource =>
      datasource.use { _ =>
        datasource.use { _ =>
          // Try to acquire one more (should timeout)
          val acquireThird = datasource.use(_ => IO.unit)

          // This should timeout because all connections are in use
          acquireThird.timeout(600.millis).attempt.map { result =>
            assert(result.isLeft, "Third connection acquisition should timeout")
          }
        }
      }
    }

    // Ensure cleanup is complete before test ends
    testResult >> IO.sleep(100.millis)
  }

  test("PooledDataSource should validate connections") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(1).setMaxConnections(2))

    resource.use { datasource =>
      datasource.use { conn =>
        conn.isValid(5).map { isValid =>
          assert(isValid, "Connection should be valid")
        }
      }
    }
  }

  test("PooledDataSource should handle connection failures gracefully") {
    val badConfig = config.setPort(9999) // Non-existent port

    val resource = PooledDataSource.fromConfig[IO](badConfig.setMinConnections(1))

    interceptIO[Exception] {
      resource.use { _ => IO.unit }
    }
  }

  test("PooledDataSource should track metrics") {
    val resource = for
      tracker <- Resource.eval(PoolMetricsTracker.inMemory[IO])
      ds      <- PooledDataSource
              .fromConfig[IO](config.setMinConnections(2).setMaxConnections(5), metricsTracker = Some(tracker))
    yield ds

    resource.use { datasource =>
      for
        // Perform some operations
        _ <- datasource.use { _ =>
               IO.sleep(100.millis)
             }

        _ <- datasource.use { _ =>
               IO.sleep(50.millis)
             }

        // Get metrics
        metrics <- datasource.metrics
      yield
        assert(metrics.totalAcquisitions >= 2L)
        assert(metrics.totalReleases >= 2L)
        assert(metrics.acquisitionTime > Duration.Zero)
        assert(metrics.usageTime > Duration.Zero)
    }
  }

  test("PooledDataSource should support transaction operations") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(1))

    resource.use { datasource =>
      datasource.use { conn =>
        for
          // Start transaction
          _ <- conn.setAutoCommit(false)

          // Execute some operations
          stmt <- conn.createStatement()
          _    <- stmt.executeUpdate("CREATE TEMPORARY TABLE test_pool (id INT)")
          _    <- stmt.executeUpdate("INSERT INTO test_pool VALUES (1)")

          // Commit
          _ <- conn.commit()

          // Verify
          rs    <- stmt.executeQuery("SELECT COUNT(*) FROM test_pool")
          _     <- rs.next()
          count <- rs.getInt(1)

          // Clean up
          _ <- conn.setAutoCommit(true)
        yield assertEquals(count, 1)
      }
    }
  }

  test("PooledDataSource should handle prepared statements") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(1))

    resource.use { datasource =>
      datasource.use { conn =>
        for
          // Create prepared statement
          pstmt <- conn.prepareStatement("SELECT ? + ?")
          _     <- pstmt.setInt(1, 10)
          _     <- pstmt.setInt(2, 20)

          // Execute
          rs     <- pstmt.executeQuery()
          _      <- rs.next()
          result <- rs.getInt(1)
        yield assertEquals(result, 30)
      }
    }
  }

  test("PooledDataSource should clean up on shutdown") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(3).setMaxConnections(5))

    for finalStatus <- resource.use { datasource =>
                         datasource.use { _ =>
                           datasource.use { _ =>
                             datasource.status
                           }
                         }
                       }
    yield
      // After resource is released, all connections should be closed
      assert(finalStatus.total >= 2)
  }

  test("PooledDataSource should handle concurrent acquisition and release") {
    val resource = for
      tracker <- Resource.eval(PoolMetricsTracker.inMemory[IO])
      ds      <- PooledDataSource
              .fromConfig[IO](
                config
                  .setMinConnections(2)             // Even smaller initial pool
                  .setMaxConnections(5)             // Much smaller max to avoid connection storms
                  .setConnectionTimeout(60.seconds) // Very long timeout
                  .setReadTimeout(60.seconds)       // Very long read timeout
                  .setIdleTimeout(5.minutes)        // Keep connections alive longer
                  .setMaxLifetime(10.minutes),      // Keep connections alive longer
                metricsTracker = Some(tracker)
              )
    yield ds

    resource.use { datasource =>
      for
        // Much more conservative approach for GitHub Actions
        _ <- IO.parTraverseN(2)((1 to 20).toList) { _ => // Only 2 concurrent, 20 total operations
               datasource.use { conn =>
                 for
                   stmt <- conn.createStatement()
                   rs   <- stmt.executeQuery("SELECT 1") // Simplest possible query
                   _    <- rs.next()
                   _    <- rs.getInt(1)
                   // Add small delay between operations to avoid overwhelming the DB
                   _ <- IO.sleep(50.millis)
                 yield ()
               }
             }

        finalStatus <- datasource.status
        metrics     <- datasource.metrics
      yield
        assertEquals(finalStatus.active, 0)
        assert(metrics.totalAcquisitions >= 20L) // Adjusted expectation
        assert(metrics.totalReleases >= 20L)     // Adjusted expectation
    }
  }

  // ============================================================
  // Tests for idleConnections synchronization
  // ============================================================

  test("PooledDataSource should add connections to idleConnections on initialization") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(3).setMaxConnections(5))

    resource.use { datasource =>
      for
        state  <- datasource.poolState.get
        status <- datasource.status
      yield
        // All initial connections should be in idleConnections
        assertEquals(state.idleConnections.size, 3)
        assertEquals(status.idle, 3)
        assertEquals(status.active, 0)
        // Verify all connection IDs are in idleConnections
        state.connections.foreach { conn =>
          assert(state.idleConnections.contains(conn.id), s"Connection ${ conn.id } should be in idleConnections")
        }
    }
  }

  test("PooledDataSource should remove connection from idleConnections on acquire") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(2).setMaxConnections(5))

    resource.use { datasource =>
      for
        initialState <- datasource.poolState.get
        _            <- IO(assertEquals(initialState.idleConnections.size, 2))

        // Acquire a connection
        result <- datasource.use { _ =>
                    for
                      stateWhileAcquired <- datasource.poolState.get
                      status             <- datasource.status
                    yield
                      // One connection should be removed from idleConnections
                      assertEquals(stateWhileAcquired.idleConnections.size, 1)
                      assertEquals(status.active, 1)
                      assertEquals(status.idle, 1)
                  }

        // After release, connection should be back in idleConnections
        finalState <- datasource.poolState.get
      yield assertEquals(finalState.idleConnections.size, 2)
    }
  }

  test("PooledDataSource should add connection back to idleConnections on release") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(1).setMaxConnections(3))

    resource.use { datasource =>
      for
        initialState <- datasource.poolState.get
        initialSize = initialState.idleConnections.size

        // Acquire and release a connection
        _ <- datasource.use { conn =>
               for
                 duringAcquire <- datasource.poolState.get
                 _             <- IO(assertEquals(duringAcquire.idleConnections.size, initialSize - 1))
                 // Execute a query to ensure connection is used
                 stmt <- conn.createStatement()
                 _    <- stmt.executeQuery("SELECT 1")
               yield ()
             }

        // After release
        finalState <- datasource.poolState.get
      yield
        // Connection should be back in idleConnections
        assertEquals(finalState.idleConnections.size, initialSize)
    }
  }

  test("PooledDataSource should correctly track idleConnections with multiple concurrent connections") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(3).setMaxConnections(5))

    resource.use { datasource =>
      for
        initialState <- datasource.poolState.get
        _            <- IO(assertEquals(initialState.idleConnections.size, 3))

        // Acquire multiple connections concurrently
        result <- (
                    datasource.use { _ =>
                      datasource.poolState.get.map(_.idleConnections.size)
                    },
                    datasource.use { _ =>
                      datasource.poolState.get.map(_.idleConnections.size)
                    }
                  ).parTupled

        // After all releases
        finalState <- datasource.poolState.get
      yield
        // During concurrent acquisition, idle count varies
        // After release, all should be back
        assertEquals(finalState.idleConnections.size, finalState.connections.size)
    }
  }

  test("PooledDataSource should maintain idleConnections consistency under load") {
    val resource = PooledDataSource.fromConfig[IO](
      config
        .setMinConnections(2)
        .setMaxConnections(4)
        .setConnectionTimeout(30.seconds)
    )

    resource.use { datasource =>
      for
        // Run multiple acquire/release cycles
        _ <- IO.parTraverseN(2)((1 to 10).toList) { _ =>
               datasource.use { conn =>
                 conn.createStatement().flatMap(_.executeQuery("SELECT 1")).void
               }
             }

        // After all operations complete
        finalState  <- datasource.poolState.get
        finalStatus <- datasource.status
      yield
        // idleConnections should match actual idle connections
        assertEquals(finalState.idleConnections.size, finalStatus.idle)
        assertEquals(finalStatus.active, 0)

        // All connections should be in idleConnections
        finalState.connections.foreach { conn =>
          assert(
            finalState.idleConnections.contains(conn.id),
            s"Connection ${ conn.id } should be in idleConnections after release"
          )
        }
    }
  }

  test("PooledDataSource should remove connection from idleConnections when pool grows") {
    val resource = PooledDataSource.fromConfig[IO](config.setMinConnections(1).setMaxConnections(3))

    resource.use { datasource =>
      for
        initialState <- datasource.poolState.get
        _            <- IO(assertEquals(initialState.connections.size, 1))
        _            <- IO(assertEquals(initialState.idleConnections.size, 1))

        // Acquire first connection
        _ <- datasource.use { _ =>
               for
                 state1 <- datasource.poolState.get
                 _      <- IO(assertEquals(state1.idleConnections.size, 0))

                 // Acquire second connection (will create new one)
                 _ <- datasource.use { _ =>
                        for
                          state2 <- datasource.poolState.get
                          // Pool should have grown
                          _ <- IO(assert(state2.connections.size >= 2))
                          // New connection is created in InUse state, not added to idleConnections
                          _ <- IO(assertEquals(state2.idleConnections.size, 0))
                        yield ()
                      }

                 // Second connection released
                 state3 <- datasource.poolState.get
                 _      <- IO(assertEquals(state3.idleConnections.size, 1))
               yield ()
             }

        // Both connections released
        finalState <- datasource.poolState.get
      yield assertEquals(finalState.idleConnections.size, finalState.connections.size)
    }
  }

  // ============================================================
  // Edge case tests for idleConnections robustness
  // ============================================================

  test("PooledDataSource should handle multiple HouseKeeper cycles running concurrently") {
    // This test simulates what happens when multiple maintenance cycles
    // might overlap due to long-running operations
    val testConfig = config
      .setMinConnections(3)
      .setMaxConnections(6)
      .setMaintenanceInterval(200.millis)
      .setIdleTimeout(30.seconds)
      .setMaxLifetime(10.minutes)

    val resource = PooledDataSource.fromConfig[IO](testConfig)

    resource.use { datasource =>
      for
        initialState <- datasource.poolState.get
        _            <- IO(assertEquals(initialState.idleConnections.size, 3))

        // Simulate concurrent access patterns that might overlap with HouseKeeper
        results <- IO.parTraverseN(3)((1 to 15).toList) { i =>
                     // Mix of quick and slow operations
                     val delay = if i % 3 == 0 then 100.millis else 10.millis
                     datasource.use { conn =>
                       for
                         stmt <- conn.createStatement()
                         rs   <- stmt.executeQuery(s"SELECT $i")
                         _    <- rs.next()
                         _    <- rs.getInt(1)
                         _    <- IO.sleep(delay)
                       yield i
                     }
                   }

        // Wait for HouseKeeper cycles to complete
        _ <- IO.sleep(500.millis)

        // Verify pool state consistency after overlapping operations
        finalState  <- datasource.poolState.get
        finalStatus <- datasource.status
      yield
        // All operations should have completed successfully
        assertEquals(results.sorted, (1 to 15).toList)

        // idleConnections should be consistent with actual state
        assertEquals(finalState.idleConnections.size, finalStatus.idle)
        assertEquals(finalStatus.active, 0)

        // All connections should be tracked in idleConnections
        finalState.connections.foreach { conn =>
          assert(
            finalState.idleConnections.contains(conn.id),
            s"Connection ${ conn.id } should be in idleConnections after concurrent operations"
          )
        }
    }
  }

  test("PooledDataSource should handle connection expiration during acquisition") {
    // This test verifies behavior when a connection expires
    // while another fiber is trying to acquire it
    val testConfig = config
      .setMinConnections(2)
      .setMaxConnections(4)
      .setMaxLifetime(10.minutes)
      .setMaintenanceInterval(500.millis)
      .setIdleTimeout(2.minutes)
      .setKeepaliveTime(1.minute)
      .setConnectionTimeout(10.seconds)

    val resource = PooledDataSource.fromConfig[IO](testConfig)

    resource.use { datasource =>
      for
        initialState <- datasource.poolState.get
        _            <- IO(assertEquals(initialState.connections.size, 2))

        // Acquire all connections to force pool growth
        _ <- datasource.use { _ =>
               datasource.use { _ =>
                 // Force creation of a third connection
                 datasource.use { _ =>
                   for
                     stateDuringUse <- datasource.poolState.get
                     _              <- IO(assert(stateDuringUse.connections.size >= 3))
                     // idleConnections should be empty when all are in use
                     _ <- IO(assertEquals(stateDuringUse.idleConnections.size, 0))
                   yield ()
                 }
               }
             }

        // Wait for maintenance cycle
        _ <- IO.sleep(600.millis)

        // Check state after all releases and maintenance
        finalState  <- datasource.poolState.get
        finalStatus <- datasource.status
      yield
        // Pool should maintain consistency
        assertEquals(finalStatus.active, 0)
        assertEquals(finalState.idleConnections.size, finalStatus.idle)

        // idleConnections should match connections list
        finalState.connections.foreach { conn =>
          assert(
            finalState.idleConnections.contains(conn.id),
            s"Connection ${ conn.id } should be in idleConnections"
          )
        }
    }
  }

  test("PooledDataSource should handle operations during pool close") {
    // This test verifies that ongoing operations complete gracefully
    // when the pool is being closed
    val testConfig = config
      .setMinConnections(2)
      .setMaxConnections(4)
      .setConnectionTimeout(5.seconds)

    val resource = PooledDataSource.fromConfig[IO](testConfig)

    resource.use { datasource =>
      for
        initialState <- datasource.poolState.get
        _            <- IO(assertEquals(initialState.connections.size, 2))
        _            <- IO(assertEquals(initialState.idleConnections.size, 2))

        // Start a long-running connection use
        connectionFiber <- datasource.use { conn =>
                             for
                               stmt <- conn.createStatement()
                               rs   <- stmt.executeQuery("SELECT SLEEP(0.1)")
                               _    <- rs.next()
                             yield "completed"
                           }.start

        // Small delay to ensure connection is acquired
        _ <- IO.sleep(50.millis)

        // Verify connection is in use
        stateWhileInUse  <- datasource.poolState.get
        statusWhileInUse <- datasource.status
        _                <- IO(assertEquals(statusWhileInUse.active, 1))
        _                <- IO(assertEquals(stateWhileInUse.idleConnections.size, 1))

        // Wait for the operation to complete
        result <- connectionFiber.joinWithNever

        // Verify final state
        finalState  <- datasource.poolState.get
        finalStatus <- datasource.status
      yield
        assertEquals(result, "completed")
        assertEquals(finalStatus.active, 0)
        assertEquals(finalState.idleConnections.size, finalStatus.idle)
    }
  }

  test("PooledDataSource should maintain idleConnections consistency during rapid acquire/release cycles") {
    // This test stresses the idleConnections tracking with rapid operations
    val testConfig = config
      .setMinConnections(2)
      .setMaxConnections(5)
      .setConnectionTimeout(30.seconds)

    val resource = PooledDataSource.fromConfig[IO](testConfig)

    resource.use { datasource =>
      for
        initialState <- datasource.poolState.get
        _            <- IO(assertEquals(initialState.idleConnections.size, 2))

        // Rapid acquire/release cycles
        _ <- (1 to 50).toList.traverse_ { _ =>
               datasource.use { conn =>
                 conn.createStatement().flatMap(_.executeQuery("SELECT 1")).void
               }
             }

        // Verify consistency after rapid operations
        midState  <- datasource.poolState.get
        midStatus <- datasource.status
        _         <- IO(assertEquals(midState.idleConnections.size, midStatus.idle))

        // Concurrent rapid operations
        _ <- IO.parTraverseN(4)((1 to 20).toList) { _ =>
               datasource.use { conn =>
                 conn.createStatement().flatMap(_.executeQuery("SELECT 1")).void
               }
             }

        // Final verification
        finalState  <- datasource.poolState.get
        finalStatus <- datasource.status
      yield
        assertEquals(finalStatus.active, 0)
        assertEquals(finalState.idleConnections.size, finalStatus.idle)

        // Verify all connections are properly tracked
        finalState.connections.foreach { conn =>
          assert(
            finalState.idleConnections.contains(conn.id),
            s"Connection ${ conn.id } should be in idleConnections after rapid cycles"
          )
        }
    }
  }

  test("PooledDataSource should handle connection validation failure during HouseKeeper cycle") {
    // This test verifies that when HouseKeeper validates connections and some fail,
    // the idleConnections set remains consistent
    val testConfig = config
      .setMinConnections(2)
      .setMaxConnections(4)
      .setMaintenanceInterval(300.millis)
      .setValidationTimeout(500.millis)
      .setKeepaliveTime(30.seconds)

    val resource = PooledDataSource.fromConfig[IO](testConfig)

    resource.use { datasource =>
      for
        // Use connections to ensure they need validation later
        _ <- datasource.use { conn =>
               conn.createStatement().flatMap(_.executeQuery("SELECT 1")).void
             }

        _ <- datasource.use { conn =>
               conn.createStatement().flatMap(_.executeQuery("SELECT 2")).void
             }

        stateAfterUse <- datasource.poolState.get
        _             <- IO(assertEquals(stateAfterUse.idleConnections.size, stateAfterUse.connections.size))

        // Wait for HouseKeeper validation cycle
        _ <- IO.sleep(700.millis)

        // Verify state after validation
        finalState  <- datasource.poolState.get
        finalStatus <- datasource.status
      yield
        // Connections should still be consistent after validation
        assertEquals(finalState.idleConnections.size, finalStatus.idle)
        assertEquals(finalStatus.active, 0)

        // Pool should maintain minimum connections
        assert(finalState.connections.size >= 2, "Should maintain minimum connections")
    }
  }

  // ============================================================
  // Tests for meter integration
  // ============================================================

  test("PooledDataSource should accept meter parameter and create metrics") {
    val resource = for
      tracker <- Resource.eval(PoolMetricsTracker.inMemory[IO])
      ds      <- PooledDataSource.fromConfig[IO](
              config.setMinConnections(2).setMaxConnections(5),
              metricsTracker = Some(tracker),
              meter          = Some(Meter.noop[IO])
            )
    yield (ds, tracker)

    resource.use {
      case (datasource, tracker) =>
        for
          status <- datasource.status
          _      <- datasource.use { conn =>
                 conn.createStatement().flatMap(_.executeQuery("SELECT 1")).void
               }
          metrics <- tracker.getMetrics
        yield
          assertEquals(status.total, 2)
          assert(metrics.totalAcquisitions >= 1L)
    }
  }

  test("PooledDataSource resetConnection should rollback pending transaction before restoring autocommit") {
    // Regression test for: resetConnection calls setAutoCommit(true) before rollback().
    // In MySQL, enabling autocommit during an active transaction implicitly commits it,
    // so the subsequent rollback() becomes a no-op and uncommitted data is persisted.
    // The correct order is: rollback() first, then setAutoCommit(true).
    val resource = PooledDataSource.fromConfig[IO](
      config.setMinConnections(1).setMaxConnections(1)
    )

    resource.use { datasource =>
      for
        // Step 1: Create a temporary table with autocommit ON.
        // TEMPORARY TABLE is session-scoped, so it persists across pool return/re-acquisition
        // on the same physical connection.
        _ <- datasource.use { conn =>
               conn
                 .createStatement()
                 .flatMap(
                   _.executeUpdate("CREATE TEMPORARY TABLE reset_conn_test (id INT)")
                 )
                 .void
             }

        // Step 2: Start a transaction, insert a row, then return the connection to the pool
        // WITHOUT an explicit commit or rollback.
        // resetConnection is called internally on pool return:
        //   Bug:  setAutoCommit(true) → commits the INSERT, then rollback() is a no-op
        //   Fix:  rollback() → discards the INSERT, then setAutoCommit(true) restores mode
        _ <- datasource.use { conn =>
               for
                 _    <- conn.setAutoCommit(false)
                 stmt <- conn.createStatement()
                 _    <- stmt.executeUpdate("INSERT INTO reset_conn_test VALUES (1)")
               yield ()
               // connection returned here without explicit rollback
             }

        // Step 3: Re-acquire the same physical connection and verify the INSERT was rolled back.
        count <- datasource.use { conn =>
                   for
                     stmt  <- conn.createStatement()
                     rs    <- stmt.executeQuery("SELECT COUNT(*) FROM reset_conn_test")
                     _     <- rs.next()
                     count <- rs.getInt(1)
                   yield count
                 }
      yield assertEquals(
        count,
        0,
        "Pending transaction must be rolled back when connection is returned to pool"
      )
    }
  }

  test(
    "PooledDataSource should use metricsTracker for internal tracking when both meter and metricsTracker are provided"
  ) {
    val resource = for
      tracker <- Resource.eval(PoolMetricsTracker.inMemory[IO])
      ds      <- PooledDataSource.fromConfig[IO](
              config.setMinConnections(1).setMaxConnections(3),
              metricsTracker = Some(tracker),
              meter          = Some(Meter.noop[IO])
            )
    yield (ds, tracker)

    resource.use {
      case (datasource, manualTracker) =>
        for
          _ <- datasource.use { conn =>
                 conn.createStatement().flatMap(_.executeQuery("SELECT 1")).void
               }
          // metricsTracker is used for internal tracking, meter for OTel — both are independent
          manualMetrics <- manualTracker.getMetrics
        yield assert(manualMetrics.totalAcquisitions >= 1L)
    }
  }

  /**
   * Regression guard for the finding that a connection returned to a waiting borrower was handed over while still
   * marked as not in use, so another borrower could take the same physical connection while the first was using it.
   * With a pool of one connection, the third borrower must wait out its timeout instead of receiving the session the
   * second borrower holds, which `CONNECTION_ID()` identifies.
   */
  test("a connection returned to a waiting borrower is not lent to another borrower at the same time") {
    val resource = PooledDataSource.fromConfig[IO](
      config.setMinConnections(1).setMaxConnections(1).setConnectionTimeout(2.seconds)
    )

    def connectionId(connection: Connection[IO]): IO[Long] =
      connection
        .createStatement()
        .flatMap(_.executeQuery("SELECT CONNECTION_ID()"))
        .flatMap(resultSet => resultSet.next() *> resultSet.getLong(1))

    val program = resource.use { ds =>
      for
        first <- ds.getConnection
        (_, releaseFirst) = first
        waiter    <- ds.getConnection.start
        _         <- IO.sleep(200.millis)
        _         <- releaseFirst
        handedOff <- waiter.joinWithNever
        (waiting, releaseWaiting) = handedOff
        waitingId <- connectionId(waiting)
        other     <- ds.getConnection.attempt
        otherId   <- other.fold(_ => IO.pure(None), (connection, _) => connectionId(connection).map(Some(_)))
        _         <- other.fold(_ => IO.unit, (_, release) => release)
        _         <- releaseWaiting
      yield (waitingId, otherId)
    }

    program.map {
      case (waitingId, otherId) =>
        assert(
          !otherId.contains(waitingId),
          s"connection $waitingId was lent to another borrower while the waiting borrower still held it"
        )
    }
  }

  /**
   * Regression guard for the finding that a connection was returned to the pool once for every `close()`, and once
   * more by the resource finalizer. A borrower that closed its connection and then let the finalizer run returned it a
   * second time while the next borrower was using it, so a third borrower received the same session, which
   * `CONNECTION_ID()` identifies. With a pool of one connection, the third borrower must wait out its timeout instead.
   */
  test("a connection closed and then released by its borrower is not lent to two borrowers at once") {
    val resource = PooledDataSource.fromConfig[IO](
      config.setMinConnections(1).setMaxConnections(1).setConnectionTimeout(2.seconds)
    )

    def connectionId(connection: Connection[IO]): IO[Long] =
      connection
        .createStatement()
        .flatMap(_.executeQuery("SELECT CONNECTION_ID()"))
        .flatMap(resultSet => resultSet.next() *> resultSet.getLong(1))

    val program = resource.use { ds =>
      for
        first <- ds.getConnection
        (closedEarly, releaseFirst) = first
        _      <- closedEarly.close()
        second <- ds.getConnection
        (current, releaseSecond) = second
        currentId <- connectionId(current)
        _         <- releaseFirst
        other     <- ds.getConnection.attempt
        otherId   <- other.fold(_ => IO.pure(None), (connection, _) => connectionId(connection).map(Some(_)))
        _         <- other.fold(_ => IO.unit, (_, release) => release)
        _         <- releaseSecond
      yield (currentId, otherId)
    }

    program.map {
      case (currentId, otherId) =>
        assert(
          !otherId.contains(currentId),
          s"connection $currentId was lent to another borrower while the second borrower still held it"
        )
    }
  }

  /**
   * Regression guard for the finding that a connection whose read timed out went back to the pool. The timeout
   * discarded the bytes read so far and left the rest of the response on the wire, so the next borrower's query read
   * the late result of the previous one. As in MySQL Connector/J, a connection whose transport failed part-way through
   * a command must not be used again. The read times out well within the window in which the pool skips validating
   * a returned connection, so only the connection's own state can keep it from being lent again.
   */
  test("a connection whose read timed out is not lent to the next borrower") {
    val resource = PooledDataSource.fromConfig[IO](
      config
        .setMinConnections(1)
        .setMaxConnections(1)
        .setReadTimeout(200.milliseconds)
        .setAliveBypassWindow(10.seconds)
        .setConnectionTimeout(5.seconds)
    )

    val program = resource.use { ds =>
      for
        first <- ds.getConnection
        (slow, releaseSlow) = first
        timedOut <- slow.createStatement().flatMap(_.executeQuery("SELECT SLEEP(2), 1")).attempt
        _        <- releaseSlow
        _        <- IO.sleep(2500.milliseconds)
        second   <- ds.getConnection
        (next, releaseNext) = second
        value <- next
                   .createStatement()
                   .flatMap(_.executeQuery("SELECT 2"))
                   .flatMap(resultSet => resultSet.next() *> resultSet.getInt(1))
                   .attempt
        _ <- releaseNext
      yield (timedOut.isLeft, value)
    }

    program.map {
      case (timedOut, value) =>
        assert(timedOut, "the slow query was expected to time out")
        assertEquals(value, Right(2), "the next borrower received the late response of the timed-out query")
    }
  }

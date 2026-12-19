/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.pool

import scala.concurrent.duration.*

import cats.syntax.all.*

import cats.effect.*

import org.typelevel.otel4s.trace.Tracer

import ldbc.connector.*
import ldbc.connector.syntax.*

class ConnectionOwnershipTest extends FTestPlatform:

  override def munitIOTimeout: Duration = 60.seconds

  given Tracer[IO] = Tracer.noop[IO]

  private val config = MySQLConfig.default
    .setPort(TestConfig.port)
    .setUser("ldbc")
    .setPassword("password")
    .setDatabase("connector_test")
    .setSSL(SSL.Trusted)
    .setAdaptiveSizing(false)

  private def withPool[A](config: MySQLConfig)(f: (PooledDataSource[IO], PoolMetricsTracker[IO]) => IO[A]): IO[A] =
    PoolMetricsTracker.inMemory[IO].flatMap { tracker =>
      PooledDataSource.fromConfig[IO](config, metricsTracker = Some(tracker)).use(f(_, tracker))
    }

  test("removing the same connection twice cleans it up only once") {
    withPool(config.setMinConnections(1).setMaxConnections(1)) { (datasource, tracker) =>
      for
        pooled  <- datasource.poolState.get.map(_.connections.head)
        _       <- datasource.removeConnection(pooled)
        _       <- datasource.removeConnection(pooled)
        metrics <- tracker.getMetrics
      yield assertEquals(metrics.totalRemovals, 1L)
    }
  }

  test("HouseKeeper does not remove a connection that a borrower holds") {
    val houseKeeping = config
      .setMinConnections(0)
      .setMaxConnections(1)
      .setIdleTimeout(50.millis)
      .setMaintenanceInterval(10.millis)
    withPool(houseKeeping) { (datasource, tracker) =>
      datasource.use { conn =>
        for
          pooled    <- datasource.poolState.get.map(_.connections.head)
          _         <- pooled.lastUsedAt.set(0L)
          _         <- datasource.poolState.update(s => s.copy(idleConnections = s.idleConnections + pooled.id))
          _         <- IO.sleep(300.millis)
          statement <- conn.createStatement()
          result    <- statement.executeQuery("SELECT 1").attempt
          metrics   <- tracker.getMetrics
        yield
          assert(result.isRight, s"the borrowed connection was closed under the borrower: $result")
          assertEquals(metrics.totalRemovals, 0L)
      }
    }
  }

  private def countingCloses(config: MySQLConfig, closes: Ref[IO, Int]): Resource[IO, PooledDataSource[IO]] =
    PooledDataSource.fromConfigWithBeforeAfter[IO, Unit](
      config,
      before = Some(_ => IO.unit),
      after  = Some((_, _) => closes.update(_ + 1))
    )

  test("removing the same connection from several fibers at once cleans it up only once") {
    val attempt = Ref[IO].of(0).flatMap { closes =>
      PoolMetricsTracker.inMemory[IO].flatMap { tracker =>
        PooledDataSource
          .fromConfigWithBeforeAfter[IO, Unit](
            config.setMinConnections(1).setMaxConnections(1),
            metricsTracker = Some(tracker),
            before         = Some(_ => IO.unit),
            after          = Some((_, _) => closes.update(_ + 1))
          )
          .use { datasource =>
            for
              pooled  <- datasource.poolState.get.map(_.connections.head)
              _       <- List.fill(4)(datasource.removeConnection(pooled)).parSequence_
              _       <- IO.sleep(100.millis)
              count   <- closes.get
              metrics <- tracker.getMetrics
            yield (count, metrics.totalRemovals)
          }
      }
    }
    attempt.replicateA(5).map(results => assertEquals(results.distinct, List((1, 1L))))
  }

  test("HouseKeeper removes an idle connection that nobody holds") {
    val houseKeeping = config
      .setMinConnections(0)
      .setMaxConnections(1)
      .setIdleTimeout(50.millis)
      .setMaintenanceInterval(10.millis)
    withPool(houseKeeping) { (datasource, tracker) =>
      for
        _       <- datasource.use(_ => IO.unit)
        pooled  <- datasource.poolState.get.map(_.connections.head)
        _       <- pooled.lastUsedAt.set(0L)
        removed <- tracker.getMetrics.map(_.totalRemovals).iterateUntil(_ >= 1L).timeout(5.seconds).attempt
      yield assertEquals(removed, Right(1L))
    }
  }

  test("returning a connection after the pool was closed cleans it up only once") {
    for
      closes    <- Ref[IO].of(0)
      allocated <- countingCloses(
                     config.setMinConnections(1).setMaxConnections(1).setAliveBypassWindow(Duration.Zero),
                     closes
                   ).allocated
      (datasource, closePool) = allocated
      borrowed <- datasource.getConnection
      (_, giveBack) = borrowed
      _     <- closePool
      _     <- giveBack.attempt
      _     <- IO.sleep(200.millis)
      count <- closes.get
    yield assertEquals(count, 1)
  }

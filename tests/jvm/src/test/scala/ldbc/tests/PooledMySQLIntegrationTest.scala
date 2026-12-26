/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import scala.concurrent.duration.*

import cats.effect.IO

import munit.CatsEffectSuite

import ldbc.dsl.*
import ldbc.dsl.codec.*

import ldbc.catseffect.concurrentIO
import ldbc.catseffect.toIOResource
import ldbc.catseffect.Connector
import ldbc.mysql.{ MySQLConfig, MySQLDataSource }
import ldbc.net.SSL
import ldbc.pool.{ ConnectionPoolConfig, PooledDataSource }

/**
 * End-to-end proof that an externally-built [[ldbc.pool.PooledDataSource]] drives the MySQL driver
 * natively at `F = IO`: the pool is created from a `MySQLDataSource[IO]` and handed to
 * [[ldbc.catseffect.Connector.fromDataSource]], then a `SELECT` round-trips through a borrowed connection.
 * This is the pool ⇄ driver integration point — the driver itself never creates a pool. Requires the
 * Docker MySQL at 127.0.0.1:13306.
 */
class PooledMySQLIntegrationTest extends CatsEffectSuite:

  private val config: MySQLConfig =
    MySQLConfig.default
      .setHost("127.0.0.1")
      .setPort(13306)
      .setUser("ldbc")
      .setPassword("password")
      .setDatabase("connector_test")
      .setSSL(SSL.Trusted)

  test("native IO: SELECT round-trips through an externally-built Concurrent[IO] pool") {
    val poolConfig = ConnectionPoolConfig(minConnections = 1, maxConnections = 2)
    val pool       = PooledDataSource.fromDataSource[IO](poolConfig, MySQLDataSource.fromConfig[IO](config))
    val program    = toIOResource(pool).use { ds =>
      sql"SELECT 7".query[Int].to[Option].readOnly(Connector.fromDataSource(ds))
    }
    assertIO(program, Some(7))
  }

  test("session state changed by one borrower is reset before the next borrower gets the connection") {
    val poolConfig = ConnectionPoolConfig(minConnections = 1, maxConnections = 1)
    val pool       = PooledDataSource.fromDataSource[IO](poolConfig, MySQLDataSource.fromConfig[IO](config))
    val program    = toIOResource(pool).use { ds =>
      for
        first <- ds.getConnection
        (dirty, release1) = first
        _      <- dirty.setReadOnly(true)
        _      <- dirty.setTransactionIsolation(ldbc.sql.Connection.TRANSACTION_SERIALIZABLE)
        _      <- dirty.setCatalog("world")
        _      <- release1
        second <- ds.getConnection
        (clean, release2) = second
        resultSet <-
          clean
            .createStatement()
            .flatMap(
              _.executeQuery("SELECT @@session.transaction_read_only, @@session.transaction_isolation, DATABASE()")
            )
        _         <- resultSet.next()
        readOnly  <- resultSet.getString(1)
        isolation <- resultSet.getString(2)
        database  <- resultSet.getString(3)
        _         <- release2
      yield (readOnly, isolation, database)
    }
    assertIO(program, ("0", "REPEATABLE-READ", "connector_test"))
  }

  /**
   * Regression guard for the finding that a connection returned to a waiting borrower was handed over while still
   * marked as not in use, so another borrower could take the same physical connection while the first was using it.
   * With a pool of one connection, the third borrower must wait out its timeout instead of receiving the session the
   * second borrower holds, which `CONNECTION_ID()` identifies.
   */
  test("a connection returned to a waiting borrower is not lent to another borrower at the same time") {
    val poolConfig = ConnectionPoolConfig(minConnections = 1, maxConnections = 1, connectionTimeout = 2.seconds)
    val pool       = PooledDataSource.fromDataSource[IO](poolConfig, MySQLDataSource.fromConfig[IO](config))

    def connectionId(connection: ldbc.sql.Connection[IO]): IO[Long] =
      connection
        .createStatement()
        .flatMap(_.executeQuery("SELECT CONNECTION_ID()"))
        .flatMap(resultSet => resultSet.next() *> resultSet.getLong(1))

    val program = toIOResource(pool).use { ds =>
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
   * Regression guard for the finding that the auto-commit mode recorded when a borrower first changed it was always
   * set again on return. A borrower that had called `setAutoCommit(true)` and then started a transaction with SQL left
   * the server at `autocommit=0` while the driver still recorded `true`, so the `SET autocommit=1` sent on return
   * committed the borrower's partial work. As in HikariCP, the mode is restored only when it differs from the recorded
   * one.
   */
  test("returning a connection does not commit work begun with SET autocommit=0") {
    val poolConfig = ConnectionPoolConfig(minConnections = 1, maxConnections = 1)
    val pool       = PooledDataSource.fromDataSource[IO](poolConfig, MySQLDataSource.fromConfig[IO](config))

    val program = toIOResource(pool).use { ds =>
      for
        first <- ds.getConnection
        (borrowed, releaseFirst) = first
        statement <- borrowed.createStatement()
        _         <- statement.executeUpdate("CREATE TEMPORARY TABLE `pool_implicit_commit` (`id` INT)")
        _         <- borrowed.setAutoCommit(true)
        _         <- statement.executeUpdate("SET autocommit=0")
        _         <- statement.executeUpdate("INSERT INTO `pool_implicit_commit` VALUES (1)")
        _         <- releaseFirst
        second    <- ds.getConnection
        (same, releaseSecond) = second
        check     <- same.createStatement()
        _         <- check.executeUpdate("ROLLBACK")
        resultSet <- check.executeQuery("SELECT COUNT(*) FROM `pool_implicit_commit`")
        _         <- resultSet.next()
        count     <- resultSet.getInt(1)
        _         <- releaseSecond
      yield count
    }

    assertIO(program, 0, "the borrower's uncommitted row was committed when the connection was returned")
  }

  /**
   * Regression guard for the finding that a connection was returned to the pool once for every `close()`, and once
   * more by the resource finalizer. A borrower that closed its connection and then let the finalizer run returned it a
   * second time while the next borrower was using it, so a third borrower received the same session, which
   * `CONNECTION_ID()` identifies. With a pool of one connection, the third borrower must wait out its timeout instead.
   */
  test("a connection closed and then released by its borrower is not lent to two borrowers at once") {
    val poolConfig = ConnectionPoolConfig(minConnections = 1, maxConnections = 1, connectionTimeout = 2.seconds)
    val pool       = PooledDataSource.fromDataSource[IO](poolConfig, MySQLDataSource.fromConfig[IO](config))

    def connectionId(connection: ldbc.sql.Connection[IO]): IO[Long] =
      connection
        .createStatement()
        .flatMap(_.executeQuery("SELECT CONNECTION_ID()"))
        .flatMap(resultSet => resultSet.next() *> resultSet.getLong(1))

    val program = toIOResource(pool).use { ds =>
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

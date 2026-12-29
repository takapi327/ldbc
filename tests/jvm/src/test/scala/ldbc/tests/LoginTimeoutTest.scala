/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import scala.concurrent.duration.*

import cats.effect.IO

import munit.CatsEffectSuite

import ldbc.sql.SQLTimeoutException

import ldbc.catseffect.concurrentIO
import ldbc.catseffect.toIOResource
import ldbc.mysql.{ MySQLConfig, MySQLDataSource }
import ldbc.net.SSL
import ldbc.pool.{ ConnectionPoolConfig, PooledDataSource }

/**
 * Tests that establishing a connection is bounded even when the server accepts the TCP connection and then never
 * finishes the handshake, as a stalled server or a load balancer with no healthy backend does.
 *
 * Regression guard for the finding that the handshake had no timeout: the greeting was read with no limit at all, and a
 * pool that gave up waiting left the attempt running, so every attempt against such a server leaked a socket and a
 * fiber. As in MySQL Connector/J, the handshake is bounded by the read timeout and by the login timeout, and a pool
 * hands its acquisition timeout down as the login timeout, as HikariCP does, so that an attempt the pool gave up on
 * still ends and closes its socket.
 */
class LoginTimeoutTest extends CatsEffectSuite:

  import StallingServer.*

  private def config(port: Int): MySQLConfig =
    MySQLConfig.default
      .setHost("127.0.0.1")
      .setPort(port)
      .setUser("ldbc")
      .setPassword("password")
      .setDatabase("connector_test")

  /** Connects with `source`, expecting a login timeout well before `limit`. */
  private def expectLoginTimeout(source: MySQLDataSource[IO, Unit], limit: FiniteDuration): IO[Unit] =
    source.getConnection
      .flatMap(_._2)
      .attempt
      .timeout(limit)
      .map {
        case Left(_: SQLTimeoutException) => ()
        case other                        => fail(s"expected a login timeout, but got $other")
      }

  test("the login timeout bounds waiting for the server's greeting") {
    silent.use {
      case (port, _) =>
        expectLoginTimeout(MySQLDataSource.fromConfig[IO](config(port).setLoginTimeout(1.second)), 10.seconds)
    }
  }

  test("the login timeout bounds authentication") {
    greetingOnly.use {
      case (port, _) =>
        expectLoginTimeout(MySQLDataSource.fromConfig[IO](config(port).setLoginTimeout(1.second)), 10.seconds)
    }
  }

  test("the login timeout bounds the TLS negotiation") {
    greetingOnly.use {
      case (port, _) =>
        expectLoginTimeout(
          MySQLDataSource.fromConfig[IO](config(port).setSSL(SSL.Trusted).setLoginTimeout(1.second)),
          10.seconds
        )
    }
  }

  test("the login timeout ends with the handshake and does not bound queries") {
    MySQLDataSource
      .fromConfig[IO](config(13306).setSSL(SSL.Trusted).setLoginTimeout(1.second))
      .getConnection
      .flatMap {
        case (connection, release) =>
          connection
            .createStatement()
            .flatMap(_.executeQuery("SELECT SLEEP(2), 3"))
            .flatMap(resultSet => resultSet.next() *> resultSet.getInt(2))
            .guarantee(release)
      }
      .map(value => assertEquals(value, 3))
  }

  test("the read timeout bounds waiting for the server's greeting") {
    silent.use {
      case (port, _) =>
        MySQLDataSource
          .fromConfig[IO](config(port).setReadTimeout(1.second))
          .getConnection
          .flatMap(_._2)
          .attempt
          .timeout(10.seconds)
          .map(result => assert(result.isLeft, "connecting to a server that never greets should fail"))
    }
  }

  test("a pool closes a connection attempt it gave up on when the server never answers") {
    silent.use {
      case (port, accepted) =>
        val pool = PooledDataSource.fromDataSource[IO](
          ConnectionPoolConfig(minConnections = 0, maxConnections = 1, connectionTimeout = 1.second),
          MySQLDataSource.fromConfig[IO](config(port))
        )
        toIOResource(pool).use { ds =>
          for
            attempt <- ds.getConnection.attempt
            closed  <- awaitAllClosed(accepted, 5.seconds)
          yield
            assert(attempt.isLeft, "acquiring from a server that never answers should fail")
            assert(closed, s"${ accepted.size } attempt(s) were left holding a socket to the server")
        }
    }
  }

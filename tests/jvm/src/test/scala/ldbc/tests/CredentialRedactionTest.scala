/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.IO

import org.typelevel.otel4s.trace.Tracer

import munit.CatsEffectSuite

import ldbc.catseffect.concurrentIO

/**
 * Tests that no object a connection or a pool is made of shows the password when it is turned into a string, as happens
 * when one ends up in a log line or an exception message.
 *
 * Regression guard for the finding that the host information kept the password in a case class, so the connection, its
 * protocol and the pooled connection that hold it, and the legacy pool, which kept the password itself, all printed it
 * in plain text. As in MySQL Connector/J, whose `HostInfo` leaves the password out and whose connection and data source
 * do not print their contents, the password is never part of the text.
 */
class CredentialRedactionTest extends CatsEffectSuite:

  given Tracer[IO] = Tracer.noop[IO]

  private val password = "securepassword"

  private def assertRedacted(description: String, text: String): Unit =
    assert(!text.contains(password), s"$description shows the password: $text")

  test("ldbc-mysql: host information does not show the password") {
    assertRedacted(
      "HostInfo",
      ldbc.mysql.net.HostInfo("127.0.0.1", 13306, "ldbc_ssl_user", Some(password), None).toString
    )
  }

  test("ldbc-mysql: a connection, and the pooled connection that holds it, do not show the password") {
    ldbc.mysql.MySQLDataSource
      .fromConfig[IO](
        ldbc.mysql.MySQLConfig.default
          .setHost("127.0.0.1")
          .setPort(13306)
          .setUser("ldbc_ssl_user")
          .setPassword(password)
          .setDatabase("world")
          .setSSL(ldbc.net.SSL.Trusted)
      )
      .getConnection
      .flatMap {
        case (connection, release) =>
          (for
            state         <- ldbc.effect.Ref.of[IO, ldbc.pool.ConnectionState](ldbc.pool.ConnectionState.Idle)
            lastUsedAt    <- ldbc.effect.Ref.of[IO, Long](0L)
            useCount      <- ldbc.effect.Ref.of[IO, Long](0L)
            lastValidated <- ldbc.effect.Ref.of[IO, Long](0L)
            leak          <- ldbc.effect.Ref.of[IO, Option[ldbc.effect.Fiber[IO, Unit]]](None)
            bagState      <- ldbc.effect.Ref.of[IO, Int](0)
          yield
            assertRedacted("the connection", connection.toString)
            val pooled = ldbc.pool.PooledConnection[IO](
              "pooled-1",
              connection,
              IO.unit,
              state,
              0L,
              lastUsedAt,
              useCount,
              lastValidated,
              leak,
              bagState
            )
            assertRedacted("the pooled connection", pooled.toString)
          ).guarantee(release)
      }
  }

  private val legacyConfig: ldbc.connector.MySQLConfig =
    ldbc.connector.MySQLConfig.default
      .setHost("127.0.0.1")
      .setPort(13306)
      .setUser("ldbc_ssl_user")
      .setPassword(password)
      .setDatabase("world")
      .setSSL(ldbc.connector.SSL.Trusted)

  test("ldbc-connector: host information does not show the password") {
    assertRedacted(
      "HostInfo",
      ldbc.connector.net.HostInfo("127.0.0.1", 13306, "ldbc_ssl_user", Some(password), None).toString
    )
  }

  test("ldbc-connector: a connection, and the pooled connection that holds it, do not show the password") {
    ldbc.connector.MySQLDataSource.fromConfig[IO](legacyConfig).getConnection.flatMap {
      case (connection, release) =>
        (for
          state         <- IO.ref(ldbc.connector.pool.ConnectionState.Idle)
          lastUsedAt    <- IO.ref(0L)
          useCount      <- IO.ref(0L)
          lastValidated <- IO.ref(0L)
          leak          <- IO.ref(Option.empty[cats.effect.Fiber[IO, Throwable, Unit]])
          bagState      <- IO.ref(0)
        yield
          assertRedacted("the connection", connection.toString)
          val pooled = ldbc.connector.pool.PooledConnection[IO](
            "pooled-1",
            connection,
            IO.unit,
            state,
            0L,
            lastUsedAt,
            useCount,
            lastValidated,
            leak,
            bagState
          )
          assertRedacted("the pooled connection", pooled.toString)
        ).guarantee(release)
    }
  }

  test("ldbc-connector: the pool does not show the password") {
    ldbc.connector.pool.PooledDataSource
      .fromConfig[IO](legacyConfig.setMinConnections(0).setMaxConnections(1))
      .use(pool => IO(assertRedacted("the pool", pool.toString)))
  }

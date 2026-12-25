/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import scala.concurrent.duration.*

import cats.effect.IO

import munit.CatsEffectSuite

/**
 * Tests that the server's greeting is read the way every later packet is, as MySQL Connector/J reads it through the
 * same packet reader: the 4-byte header and the payload are each read until all their bytes have arrived, a length
 * above `maxAllowedPacket` is refused before the payload is read, and an ERR packet sent in place of the greeting is
 * reported as the server's error, with the SQL state Connector/J gives its error number.
 *
 * A read returns at most the requested number of bytes, so reading the greeting with a single read failed, or decoded
 * a truncated payload, whenever the greeting arrived over more than one read.
 */
trait GreetingFramingTestBase extends CatsEffectSuite:

  /** Connects to `127.0.0.1:port` over plaintext and returns the result of `SELECT 1`. */
  def selectOne(port: Int): IO[Int]

  /** Opens a connection to `127.0.0.1:port` over plaintext with `maxAllowedPacket` and closes it. */
  def connect(port: Int, maxAllowedPacket: Int): IO[Unit]

  /** The vendor error code of `error`, if it is an SQL exception of the driver under test. */
  def errorCode(error: Throwable): Option[Int]

  /** The SQL state of `error`, if it is an SQL exception of the driver under test. */
  def sqlState(error: Throwable): Option[String]

  /** Whether `error` reports a packet above `maxAllowedPacket`. */
  def isPacketTooBig(error: Throwable): Boolean

  test("the relay stands in for a greeting split across many reads: MySQL Connector/J reads through it") {
    GreetingServer.fragmenting(13306).use { port =>
      IO.blocking {
        val connection = java.sql.DriverManager.getConnection(
          s"jdbc:mysql://127.0.0.1:$port/connector_test?sslMode=DISABLED&allowPublicKeyRetrieval=true",
          "ldbc",
          "password"
        )
        try
          val resultSet = connection.createStatement().executeQuery("SELECT 1")
          resultSet.next()
          resultSet.getInt(1)
        finally connection.close()
      }.map(value => assertEquals(value, 1))
    }
  }

  test("a greeting that arrives over many reads is read in full") {
    GreetingServer.fragmenting(13306).use(port => selectOne(port).timeout(30.seconds)).map(assertEquals(_, 1))
  }

  test("an ERR packet sent in place of the greeting: MySQL Connector/J reports the server's error") {
    GreetingServer.rejecting(1040, "Too many connections").use { port =>
      IO.blocking(
        java.sql.DriverManager
          .getConnection(s"jdbc:mysql://127.0.0.1:$port/connector_test?sslMode=DISABLED", "ldbc", "password")
      ).attempt
        .map {
          case Left(error: java.sql.SQLException) =>
            assertEquals(error.getErrorCode, 1040)
            assertEquals(error.getSQLState, "08004")
            assert(error.getMessage.contains("Too many connections"), error.getMessage)
          case other => fail(s"expected the server's error, but got $other")
        }
    }
  }

  test("an ERR packet sent in place of the greeting is reported as the server's error") {
    GreetingServer.rejecting(1040, "Too many connections").use { port =>
      connect(port, 65535).attempt.timeout(10.seconds).map {
        case Left(error) =>
          assertEquals(errorCode(error), Some(1040), s"unexpected error: $error")
          assertEquals(sqlState(error), Some("08004"))
          assert(error.getMessage.contains("Too many connections"), error.getMessage)
        case Right(_) => fail("the connection should have been refused")
      }
    }
  }

  test("a greeting longer than maxAllowedPacket is refused without waiting for its payload") {
    GreetingServer.oversized(1000000).use { port =>
      connect(port, 65535).attempt.timeout(10.seconds).map {
        case Left(error) => assert(isPacketTooBig(error), s"expected a packet-too-big error, but got $error")
        case Right(_)    => fail("the connection should have been refused")
      }
    }
  }

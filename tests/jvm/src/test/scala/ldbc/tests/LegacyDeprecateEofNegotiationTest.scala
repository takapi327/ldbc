/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.IO

import org.typelevel.otel4s.trace.Tracer

import munit.CatsEffectSuite

import ldbc.sql.Connection

import ldbc.connector.{ MySQLConfig, MySQLDataSource }

/**
 * Tests that the legacy ldbc-connector reads results correctly from a server that does not support `CLIENT_DEPRECATE_EOF`.
 *
 * Regression guard for the finding that the client assumed the flag without checking that the server supports it.
 * Such a server ends the column definitions with an EOF packet, which the client took for the end of the result set:
 * the rows and the real end were left unread, and every later command read the previous one's response. As in MySQL
 * Connector/J, the client requests only the capabilities the server announced and reads the EOF after column
 * definitions when the flag was not agreed.
 */
class LegacyDeprecateEofNegotiationTest extends CatsEffectSuite:

  given Tracer[IO] = Tracer.noop[IO]

  private def connect(port: Int, useServerPrepStmts: Boolean, useCursorFetch: Boolean = false) =
    MySQLDataSource.fromConfig[IO](
      MySQLConfig.default
        .setHost("127.0.0.1")
        .setPort(port)
        .setUser("ldbc")
        .setPassword("password")
        .setDatabase("connector_test")
        .setAllowPublicKeyRetrieval(true)
        .setUseServerPrepStmts(useServerPrepStmts)
        .setUseCursorFetch(useCursorFetch)
    )

  private def ints(connection: Connection[IO], sql: String): IO[List[Int]] =
    connection.createStatement().flatMap(_.executeQuery(sql)).flatMap { resultSet =>
      def loop(acc: List[Int]): IO[List[Int]] =
        resultSet.next().flatMap {
          case true  => resultSet.getInt(1).flatMap(value => loop(value :: acc))
          case false => IO.pure(acc.reverse)
        }
      loop(Nil)
    }

  test("every row of a result set is read, and the next statement gets its own result") {
    EofDowngradingProxy(13306).use { port =>
      connect(port, useServerPrepStmts = false).getConnection.flatMap {
        case (connection, release) =>
          (for
            rows <- ints(connection, "SELECT 1 UNION ALL SELECT 2")
            next <- ints(connection, "SELECT 3")
          yield
            assertEquals(rows, List(1, 2))
            assertEquals(next, List(3))
          ).guarantee(release)
      }
    }
  }

  test("a server-side prepared statement is prepared and executed, and the next statement gets its own result") {
    EofDowngradingProxy(13306).use { port =>
      connect(port, useServerPrepStmts = true).getConnection.flatMap {
        case (connection, release) =>
          (for
            statement <- connection.prepareStatement("SELECT ? + 1")
            _         <- statement.setInt(1, 41)
            resultSet <- statement.executeQuery()
            _         <- resultSet.next()
            value     <- resultSet.getInt(1)
            next      <- ints(connection, "SELECT 3")
          yield
            assertEquals(value, 42)
            assertEquals(next, List(3))
          ).guarantee(release)
      }
    }
  }

  /**
   * Checks how many rows the cursor yields rather than their values: reading values through a cursor in the legacy
   * connector returns wrong values even against a server that supports `CLIENT_DEPRECATE_EOF`, which is a separate
   * defect. What matters here is that the EOF ending the column definitions is not taken for rows or left unread.
   */
  test("rows are fetched through a server-side cursor, and the next statement gets its own result") {
    EofDowngradingProxy(13306).use { port =>
      connect(port, useServerPrepStmts = true, useCursorFetch = true).getConnection.flatMap {
        case (connection, release) =>
          (for
            statement <- connection.prepareStatement("SELECT 1 UNION ALL SELECT 2")
            _         <- statement.setFetchSize(1)
            resultSet <- statement.executeQuery()
            first     <- resultSet.next()
            second    <- resultSet.next()
            more      <- resultSet.next()
            _         <- statement.close()
            next      <- ints(connection, "SELECT 3")
          yield
            assertEquals((first, second, more), (true, true, false))
            assertEquals(next, List(3))
          ).guarantee(release).timeout(scala.concurrent.duration.DurationInt(20).seconds)
      }
    }
  }

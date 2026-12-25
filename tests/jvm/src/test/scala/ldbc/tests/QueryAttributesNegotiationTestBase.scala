/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.IO

import munit.CatsEffectSuite

import ldbc.sql.Connection

/**
 * Tests that server-side prepared statements run against a server that does not support `CLIENT_QUERY_ATTRIBUTES`,
 * such as MySQL before 8.0.23.
 *
 * Regression guard for the finding that `COM_STMT_EXECUTE` always carried the parameter count and an empty name after
 * each parameter type, which the protocol defines only when query attributes were agreed. A server without them read
 * those bytes as the parameter values. As in MySQL Connector/J, both are sent only when the capability was agreed.
 */
abstract class QueryAttributesNegotiationTestBase extends CatsEffectSuite:

  /** Opens a connection through the relay listening on `port`, with server-side prepared statements. */
  def connect(port: Int, useCursorFetch: Boolean): IO[(Connection[IO], IO[Unit])]

  private val withoutQueryAttributes = EofDowngradingProxy(13306, EofDowngradingProxy.QueryAttributes)

  private def withConnection[A](f: Connection[IO] => IO[A]): IO[A] = withConnection(useCursorFetch = false)(f)

  private def withConnection[A](useCursorFetch: Boolean)(f: Connection[IO] => IO[A]): IO[A] =
    withoutQueryAttributes.use { port =>
      connect(port, useCursorFetch).flatMap {
        case (connection, release) => f(connection).guarantee(release)
      }
    }

  private def nextIsThree(connection: Connection[IO]): IO[Unit] =
    connection
      .createStatement()
      .flatMap(_.executeQuery("SELECT 3"))
      .flatMap(resultSet => resultSet.next() *> resultSet.getInt(1))
      .map(value => assertEquals(value, 3, "the next statement read a result of the previous one"))

  test("the relay stands in for a server without CLIENT_QUERY_ATTRIBUTES: MySQL Connector/J runs through it") {
    withoutQueryAttributes.use { port =>
      IO.blocking {
        val connection = java.sql.DriverManager.getConnection(
          s"jdbc:mysql://127.0.0.1:$port/connector_test?sslMode=DISABLED&allowPublicKeyRetrieval=true&useServerPrepStmts=true",
          "ldbc",
          "password"
        )
        try
          val statement = connection.prepareStatement("SELECT ? + 1")
          statement.setInt(1, 41)
          val resultSet = statement.executeQuery()
          resultSet.next()
          resultSet.getInt(1)
        finally connection.close()
      }.map(value => assertEquals(value, 42))
    }
  }

  test("a server-side prepared statement binds its parameters") {
    withConnection { connection =>
      for
        statement <- connection.prepareStatement("SELECT ? + 1, ?")
        _         <- statement.setInt(1, 41)
        _         <- statement.setString(2, "two")
        resultSet <- statement.executeQuery()
        _         <- resultSet.next()
        sum       <- resultSet.getInt(1)
        text      <- resultSet.getString(2)
        _         <- nextIsThree(connection)
      yield assertEquals((sum, text), (42, "two"))
    }
  }

  test("a server-side prepared statement without parameters runs") {
    withConnection { connection =>
      for
        statement <- connection.prepareStatement("SELECT 1")
        resultSet <- statement.executeQuery()
        _         <- resultSet.next()
        value     <- resultSet.getInt(1)
        _         <- nextIsThree(connection)
      yield assertEquals(value, 1)
    }
  }

  test("rows of a statement without parameters are fetched through a server-side cursor") {
    withConnection(useCursorFetch = true) { connection =>
      for
        statement <- connection.prepareStatement("SELECT 1 UNION ALL SELECT 2")
        _         <- statement.setFetchSize(1)
        resultSet <- statement.executeQuery()
        first     <- resultSet.next()
        second    <- resultSet.next()
        more      <- resultSet.next()
        _         <- statement.close()
        _         <- nextIsThree(connection)
      yield assertEquals((first, second, more), (true, true, false))
    }
  }

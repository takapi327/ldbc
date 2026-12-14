/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql

import ldbc.sql.ResultSet

import ldbc.fx.concurrentFx
import ldbc.fx.syntax.*
import ldbc.fx.Fx
import ldbc.mysql.syntax.*
import ldbc.net.SSL
import ldbc.telemetry.*

/**
 * Tests that a statement calling a procedure reads every result the server sends.
 *
 * Regression guard for the finding that `SERVER_MORE_RESULTS_EXISTS` was ignored. A `CALL` of a procedure that
 * returns a result set is answered with that result set and then an OK packet; reading only the result set left the
 * OK packet unread, so the next command received it as its own response and every response after it was off by one.
 * As in MySQL Connector/J, the statement must read results until the server reports no more.
 */
class StoredProcedureResultsTest extends FTestPlatform:

  given Tracer[Fx] = Tracer.noop[Fx]

  private val connection = Connection[Fx](
    host     = TestConfig.host,
    port     = TestConfig.port,
    user     = TestConfig.user,
    password = Some(TestConfig.password),
    database = Some("connector_test"),
    ssl      = SSL.Trusted
  )

  private def ints(resultSet: ResultSet[Fx]): Fx[List[Int]] = resultSet.whileM[List, Int](resultSet.getInt(1))

  /** Runs `call` on one connection, then `SELECT 2`, and returns both results. */
  private def callThenSelect(call: LdbcConnection[Fx] => Fx[ResultSet[Fx]]): Fx[(List[Int], List[Int])] =
    connection.use { conn =>
      for
        called    <- call(conn).flatMap(ints)
        statement <- conn.createStatement()
        selected  <- statement.executeQuery("SELECT 2").flatMap(ints)
      yield (called, selected)
    }

  test("a CALL through a Statement does not leave a response for the next command") {
    assertFx(
      callThenSelect(conn => conn.createStatement().flatMap(_.executeQuery("CALL proc2(5)"))),
      (List(5), List(2))
    )
  }

  test("a CALL through a client-side PreparedStatement does not leave a response for the next command") {
    assertFx(
      callThenSelect(conn =>
        conn.clientPreparedStatement("CALL proc2(?)").flatMap(ps => ps.setInt(1, 5) *> ps.executeQuery())
      ),
      (List(5), List(2))
    )
  }

  test("a CALL through a server-side PreparedStatement does not leave a response for the next command") {
    assertFx(
      callThenSelect(conn =>
        conn.serverPreparedStatement("CALL proc2(?)").flatMap(ps => ps.setInt(1, 5) *> ps.executeQuery())
      ),
      (List(5), List(2))
    )
  }

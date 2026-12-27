/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql

import ldbc.sql.SQLException
import ldbc.sql.Types

import ldbc.fx.concurrentFx
import ldbc.fx.syntax.*
import ldbc.fx.Fx
import ldbc.net.SSL
import ldbc.telemetry.*

class CallableStatementTest extends FTestPlatform:

  given Tracer[Fx] = Tracer.noop[Fx]

  /** Repeats `body` while `cond` yields `true`, collecting each result in iteration order. */
  private def collectWhile[T](cond: => Fx[Boolean])(body: => Fx[T]): Fx[List[T]] =
    cond.flatMap {
      case true  => body.flatMap(t => collectWhile(cond)(body).map(t :: _))
      case false => Fx.pure(Nil)
    }

  private val connection = Connection[Fx](
    host     = TestConfig.host,
    port     = TestConfig.port,
    user     = TestConfig.user,
    password = Some(TestConfig.password),
    database = Some("connector_test"),
    ssl      = SSL.Trusted
  )

  test("The result of calling an empty procedure matches the specified value.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL proc1()")
          resultSet         <- callableStatement.executeQuery()
          value             <- resultSet.getString(1)
        yield Option(value)
      },
      Some(TestConfig.version)
    )
  }

  test("The result of calling by executeUpdate an empty procedure matches the specified value.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL proc1()")
          resultSet         <- callableStatement.executeUpdate() *> callableStatement.getResultSet()
          value             <- resultSet match
                     case Some(rs) => rs.getString(1)
                     case None     => Fx.raiseError(new Exception("No result set"))
        yield Option(value)
      },
      Some(TestConfig.version)
    )
  }

  test("The result of calling a procedure that accepts only one IN parameter argument matches the specified value.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL proc2(?)")
          resultSet         <- callableStatement.setInt(1, 1024) *> callableStatement.executeQuery()
          value             <- resultSet.getInt(1)
        yield value
      },
      1024
    )
  }

  test(
    "The result of calling a procedure that accepts one or more IN parameter arguments matches the specified value."
  ) {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL proc3(?, ?)")
          resultSet <- callableStatement.setInt(1, 1024) *> callableStatement.setString(2, "Hello") *> callableStatement
                         .executeQuery()
          v1 <- resultSet.getInt(1)
          v2 <- resultSet.getString(2)
        yield (v1, Option(v2))
      },
      (1024, Some("Hello"))
    )
  }

  test(
    "The result of calling a procedure that accepts one or more OUT parameter arguments matches the specified value."
  ) {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL proc4(?, ?)")
          _      <- callableStatement.setInt(1, 1) *> callableStatement.setInt(2, 2) *> callableStatement.executeQuery()
          param1 <- callableStatement.getInt(1)
          param2 <- callableStatement.getString(2)
        yield (param1, param2)
      },
      (-1, Some("hello"))
    )
  }

  test("The result of retrieving the In parameter with index matches the specified value.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL demoSp(?, ?)")
          resultSet <- callableStatement.setString(1, "abcdefg") *> callableStatement.setInt(2, 1) *> callableStatement
                         .executeQuery()
          value <- resultSet.getString(1)
        yield Option(value)
      },
      Some("abcdefg")
    )
  }

  test("The result of retrieving the Out parameter with index matches the specified value.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL demoSp(?, ?)")
          resultSet <- callableStatement.setString(1, "abcdefg") *> callableStatement.setInt(2, 1) *> callableStatement
                         .executeQuery()
          outParam <- callableStatement.getInt(2)
        yield outParam
      },
      2
    )
  }

  test("The result of retrieving the Out parameter with parameter name matches the specified value.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL demoSp(?, ?)")
          resultSet <- callableStatement.setString(1, "abcdefg") *> callableStatement.setInt(2, 1) *> callableStatement
                         .executeQuery()
          outParam <- callableStatement.getInt("inOutParam")
        yield outParam
      },
      2
    )
  }

  test("The results retrieved in multiple result sets returned from the procedure match the specified values.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL demoSp(?, ?)")
          hasResult <- callableStatement.setString(1, "abcdefg") *> callableStatement.setInt(2, 1) *> callableStatement
                         .execute()
          readCurrent = callableStatement.getResultSet().flatMap {
                          case Some(rs) => rs.next() *> rs.getString(1).map(Option(_))
                          case None     => Fx.raiseError(new Exception("No result set"))
                        }
          first  <- readCurrent
          others <- collectWhile(callableStatement.getMoreResults())(readCurrent)
        yield first :: others
      },
      List(Some("abcdefg"), Some("zyxwabcdefg"))
    )
  }

  test(
    "If a query is executed with the Out parameter set in advance, the execution result will match the value that was set."
  ) {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL demoSp(?, ?)")
          _                 <- callableStatement.setString(1, "abcdefg")
          _                 <- callableStatement.setInt(2, 1)
          _                 <- callableStatement.registerOutParameter(2, Types.INTEGER)
          hasResult         <- callableStatement.execute()
          value             <- callableStatement.getInt(2)
        yield value
      },
      2
    )
  }

  /**
   * As in MySQL Connector/J, an OUT parameter can be registered whether it is OUT or INOUT: registering only records it,
   * and the OUT parameters are bound to session variables and read back when the statement is executed. Registering
   * used to accept INOUT parameters only.
   */
  test("OUT-only parameters can be registered and read back after execution") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL proc4(?, ?)")
          _                 <- callableStatement.registerOutParameter(1, Types.INTEGER)
          _                 <- callableStatement.registerOutParameter(2, Types.VARCHAR)
          _                 <- callableStatement.execute()
          param1            <- callableStatement.getInt(1)
          param2            <- callableStatement.getString(2)
        yield (param1, param2)
      },
      (-1, Some("hello"))
    )
  }

  test("registering an IN parameter as an output parameter fails as in MySQL Connector/J") {
    interceptFx[SQLException](
      connection.use { conn =>
        conn.prepareCall("CALL demoSp(?, ?)").flatMap(_.registerOutParameter(1, Types.VARCHAR))
      }
    ).map(error => assert(error.getMessage.contains("Parameter number 1 is not an OUT parameter"), error.getMessage))
  }

  /**
   * MySQL Connector/J recognises a CALL after leading whitespace (`startsWithIgnoreCaseAndWs`) and turns the JDBC escape
   * `{call ...}` into `CALL ...`. Otherwise the statement was not run as a call, and its OUT parameters were never
   * read back.
   */
  test("a CALL after leading whitespace reads back its OUT parameters") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("  \n CALL demoSp(?, ?)")
          _                 <- callableStatement.setString(1, "abcdefg")
          _                 <- callableStatement.setInt(2, 1)
          _                 <- callableStatement.registerOutParameter(2, Types.INTEGER)
          _                 <- callableStatement.execute()
          value             <- callableStatement.getInt(2)
        yield value
      },
      2
    )
  }

  test("a call written with the JDBC escape syntax reads back its OUT parameters") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("{call demoSp(?, ?)}")
          _                 <- callableStatement.setString(1, "abcdefg")
          _                 <- callableStatement.setInt(2, 1)
          _                 <- callableStatement.registerOutParameter(2, Types.INTEGER)
          _                 <- callableStatement.execute()
          value             <- callableStatement.getInt(2)
        yield value
      },
      2
    )
  }

  test("The result of calling a stored function with an empty parameter argument matches the specified value.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("SELECT func1()")
          resultSet         <- callableStatement.executeQuery()
          value             <- resultSet.getInt(1)
        yield value
      },
      -1
    )
  }

  test("The result of calling a stored function with an empty parameter argument matches the specified value.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("SELECT func2()")
          resultSet         <- callableStatement.executeQuery()
          value             <- resultSet.getString(1)
        yield Option(value)
      },
      Some("hello, world")
    )
  }

  test("The result of calling a stored function with arguments matches the specified value.") {
    assertFx(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("select getPrice(?)")
          resultSet         <- callableStatement.setInt(1, 100) *> callableStatement.executeQuery()
          value             <- resultSet.getInt(1)
        yield value
      },
      110
    )
  }

  test("The registration process of Out parameter succeeds.") {
    assertFxBoolean(
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL demoSp(?, ?)")
          _                 <- callableStatement.setString(1, "abcdefg") *> callableStatement
                 .registerOutParameter(2, Types.INTEGER)
        yield true
      }
    )
  }

  test(
    "SQLException occurs if the Out parameter type of the procedure is different from the Out parameter type to be set."
  ) {
    interceptFx[SQLException](
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL demoSp(?, ?)")
          _                 <- callableStatement.setString(1, "abcdefg") *> callableStatement
                 .registerOutParameter(2, Types.VARCHAR)
        yield true
      }
    )
  }

  test("SQLException occurs if the procedure does not have an Out parameter and is preconfigured for Out.") {
    interceptFx[SQLException](
      connection.use { conn =>
        for
          callableStatement <- conn.prepareCall("CALL proc3(?, ?)")
          _                 <- callableStatement.setInt(1, 1024) *> callableStatement
                 .registerOutParameter(2, Types.VARCHAR)
        yield true
      }
    )
  }

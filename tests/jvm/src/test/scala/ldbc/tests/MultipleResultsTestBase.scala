/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.IO

import munit.CatsEffectSuite

import ldbc.sql.{ Connection, ResultSet, Statement }

/**
 * Tests that every result a statement produces can be walked with `getMoreResults`, as with MySQL Connector/J, which
 * provides the expected sequence for each case.
 *
 * Regression guard for the finding that the results after the first were read and thrown away, so `getMoreResults`
 * always answered `false` on a `Statement` or `PreparedStatement`, that a `CallableStatement` returned its first result
 * set twice, and that `Statement.execute` chose how to read the reply from the first word of the SQL, so a `CALL` was
 * read as an update. The `demoSp` procedure of the test database returns two result sets.
 */
abstract class MultipleResultsTestBase extends CatsEffectSuite:

  /** Opens a connection to the server under test, with server-side prepared statements when asked. */
  def connect(useServerPrepStmts: Boolean): IO[(Connection[IO], IO[Unit])]

  private val url = "jdbc:mysql://127.0.0.1:13306/connector_test?sslMode=REQUIRED"

  private def withConnection[A](useServerPrepStmts: Boolean)(f: Connection[IO] => IO[A]): IO[A] =
    connect(useServerPrepStmts).flatMap {
      case (connection, release) => f(connection).guarantee(release)
    }

  private def firstColumn(resultSet: ResultSet[IO]): IO[List[String]] =
    def loop(acc: List[String]): IO[List[String]] =
      resultSet.next().flatMap {
        case true  => resultSet.getString(1).flatMap(value => loop(value :: acc))
        case false => IO.pure(acc.reverse)
      }
    loop(Nil)

  /** Walks the results of `statement` the way JDBC prescribes, starting from what `execute` answered. */
  private def walk(statement: Statement[IO], first: Boolean): IO[List[String]] =
    def loop(hasResultSet: Boolean, acc: List[String]): IO[List[String]] =
      if hasResultSet then
        statement.getResultSet().flatMap {
          case Some(resultSet) =>
            firstColumn(resultSet).flatMap { rows =>
              statement.getMoreResults().flatMap(next => loop(next, s"rows${ rows.mkString("[", ",", "]") }" :: acc))
            }
          case None => IO.pure((s"missing result set" :: acc).reverse)
        }
      else
        statement.getUpdateCount().flatMap {
          case -1    => IO.pure(acc.reverse)
          case count => statement.getMoreResults().flatMap(next => loop(next, s"count($count)" :: acc))
        }
    loop(first, Nil)

  private def walkJdbc(statement: java.sql.Statement, first: Boolean): List[String] =
    val acc          = List.newBuilder[String]
    var hasResultSet = first
    var done         = false
    while !done do
      if hasResultSet then
        val resultSet = statement.getResultSet
        val rows      = Iterator.continually(resultSet.next()).takeWhile(identity).map(_ => resultSet.getString(1)).toList
        acc += s"rows${ rows.mkString("[", ",", "]") }"
      else
        val count = statement.getUpdateCount
        if count == -1 then done = true else acc += s"count($count)"
      if !done then hasResultSet = statement.getMoreResults
    acc.result()

  /** What MySQL Connector/J reports for the same statement. */
  private def expected(useServerPrepStmts: Boolean)(run: java.sql.Connection => List[String]): IO[List[String]] =
    IO.blocking {
      val connection = java.sql.DriverManager.getConnection(
        s"$url&useServerPrepStmts=$useServerPrepStmts",
        "ldbc",
        "password"
      )
      try
        connection.createStatement().execute("SET @inout = 1")
        run(connection)
      finally connection.close()
    }

  private def nextIsThree(connection: Connection[IO]): IO[Unit] =
    connection
      .createStatement()
      .flatMap(_.executeQuery("SELECT 3"))
      .flatMap(resultSet => resultSet.next() *> resultSet.getInt(1))
      .map(value => assertEquals(value, 3, "the next statement read a result of the previous one"))

  private def setInOut(connection: Connection[IO]): IO[Unit] =
    connection.createStatement().flatMap(_.execute("SET @inout = 1")).void

  test("Statement.execute walks every result of a CALL") {
    val sql = "CALL demoSp('abcd', @inout)"
    for
      want <- expected(useServerPrepStmts = false) { c =>
                val s = c.createStatement(); walkJdbc(s, s.execute(sql))
              }
      got <- withConnection(useServerPrepStmts = false) { connection =>
               for
                 _         <- setInOut(connection)
                 statement <- connection.createStatement()
                 first     <- statement.execute(sql)
                 results   <- walk(statement, first)
                 _         <- nextIsThree(connection)
               yield results
             }
    yield assertEquals(got, want)
  }

  test("Statement.executeQuery leaves the later results of a CALL to getMoreResults") {
    val sql = "CALL demoSp('abcd', @inout)"
    for
      want <- expected(useServerPrepStmts = false) { c =>
                val s = c.createStatement(); s.executeQuery(sql); walkJdbc(s, true)
              }
      got <- withConnection(useServerPrepStmts = false) { connection =>
               for
                 _         <- setInOut(connection)
                 statement <- connection.createStatement()
                 _         <- statement.executeQuery(sql)
                 results   <- walk(statement, true)
                 _         <- nextIsThree(connection)
               yield results
             }
    yield assertEquals(got, want)
  }

  test("a client-side PreparedStatement walks every result of a CALL") {
    val sql = "CALL demoSp(?, @inout)"
    for
      want <- expected(useServerPrepStmts = false) { c =>
                val s = c.prepareStatement(sql); s.setString(1, "abcd"); walkJdbc(s, s.execute())
              }
      got <- withConnection(useServerPrepStmts = false) { connection =>
               for
                 _         <- setInOut(connection)
                 statement <- connection.prepareStatement(sql)
                 _         <- statement.setString(1, "abcd")
                 first     <- statement.execute()
                 results   <- walk(statement, first)
                 _         <- nextIsThree(connection)
               yield results
             }
    yield assertEquals(got, want)
  }

  test("a server-side PreparedStatement walks every result of a CALL") {
    val sql = "CALL demoSp(?, @inout)"
    for
      want <- expected(useServerPrepStmts = true) { c =>
                val s = c.prepareStatement(sql); s.setString(1, "abcd"); walkJdbc(s, s.execute())
              }
      got <- withConnection(useServerPrepStmts = true) { connection =>
               for
                 _         <- setInOut(connection)
                 statement <- connection.prepareStatement(sql)
                 _         <- statement.setString(1, "abcd")
                 first     <- statement.execute()
                 results   <- walk(statement, first)
                 _         <- nextIsThree(connection)
               yield results
             }
    yield assertEquals(got, want)
  }

  test("a CallableStatement walks every result set of a CALL once") {
    val sql = "CALL demoSp(?, ?)"
    for
      want <- expected(useServerPrepStmts = false) { c =>
                val s = c.prepareCall(sql)
                s.setString(1, "abcd")
                s.setInt(2, 1)
                s.registerOutParameter(2, java.sql.Types.INTEGER)
                walkJdbc(s, s.execute())
              }
      got <- withConnection(useServerPrepStmts = false) { connection =>
               for
                 statement <- connection.prepareCall(sql)
                 _         <- statement.setString(1, "abcd")
                 _         <- statement.setInt(2, 1)
                 _         <- statement.registerOutParameter(2, java.sql.Types.INTEGER)
                 first     <- statement.execute()
                 results   <- walk(statement, first)
                 _         <- nextIsThree(connection)
               yield results
             }
    yield assertEquals(got, want)
  }

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.{ IO, Resource }

import munit.CatsEffectSuite

import ldbc.sql.Connection

/**
 * Tests that a `CallableStatement` runs a batch of `CALL`s, with MySQL Connector/J as the reference.
 *
 * Regression guard for the finding that adding a `CALL` to a batch always failed, because building a batch entry
 * accepted only INSERT, UPDATE and DELETE, while `prepareCall` accepts nothing but `CALL`: a `CallableStatement` batch
 * could not be used at all. As in Connector/J, a batch of `CALL`s runs and returns an update count per call, and a
 * batch on a statement with registered output parameters is refused.
 *
 * The procedures live in a database of their own, whose name starts with `ldbc_tmp_` so that the metadata tests leave
 * it out, and which is dropped afterwards.
 */
abstract class CallableBatchTestBase extends CatsEffectSuite:

  /** The database the procedures are created in; distinct per suite so that suites can run side by side. */
  def database: String

  /** Opens a connection to the server under test with `database` selected. */
  def connect: IO[(Connection[IO], IO[Unit])]

  private def jdbc[A](f: java.sql.Connection => A): IO[A] =
    IO.blocking {
      val connection = java.sql.DriverManager.getConnection(
        "jdbc:mysql://127.0.0.1:13306/?sslMode=REQUIRED",
        "ldbc",
        "password"
      )
      try f(connection)
      finally connection.close()
    }

  private val procedures: Resource[IO, Unit] =
    Resource.make(
      jdbc { connection =>
        val statement = connection.createStatement()
        statement.execute(s"DROP DATABASE IF EXISTS $database")
        statement.execute(s"CREATE DATABASE $database")
        statement.execute(s"CREATE TABLE $database.added (v INT NOT NULL)")
        statement.execute(s"CREATE PROCEDURE $database.add_row(IN v INT) INSERT INTO $database.added VALUES (v)")
        statement.execute(
          s"CREATE PROCEDURE $database.add_row_out(IN v INT, INOUT total INT) " +
            s"BEGIN INSERT INTO $database.added VALUES (v); SELECT COUNT(*) INTO total FROM $database.added; END"
        )
        ()
      }
    )(_ => jdbc(_.createStatement().execute(s"DROP DATABASE IF EXISTS $database")).void)

  private def rows: IO[Int] =
    jdbc { connection =>
      val resultSet = connection.createStatement().executeQuery(s"SELECT COUNT(*) FROM $database.added")
      resultSet.next()
      resultSet.getInt(1)
    }

  private def clear: IO[Unit] = jdbc(_.createStatement().execute(s"DELETE FROM $database.added")).void

  /** What MySQL Connector/J returns for a batch of two `add_row` calls. */
  private def expectedCounts: IO[List[Long]] =
    jdbc { connection =>
      connection.setCatalog(database)
      val statement = connection.prepareCall("CALL add_row(?)")
      statement.setInt(1, 1)
      statement.addBatch()
      statement.setInt(1, 2)
      statement.addBatch()
      statement.executeLargeBatch().toList
    } <* clear

  test("a batch of CALLs runs every call and returns an update count per call") {
    procedures.use { _ =>
      for
        want <- expectedCounts
        got  <- connect.flatMap {
                 case (connection, release) =>
                   (for
                     statement <- connection.prepareCall("CALL add_row(?)")
                     _         <- statement.setInt(1, 1) *> statement.addBatch()
                     _         <- statement.setInt(1, 2) *> statement.addBatch()
                     counts    <- statement.executeLargeBatch()
                     next      <- connection
                               .createStatement()
                               .flatMap(_.executeQuery("SELECT 3"))
                               .flatMap(resultSet => resultSet.next() *> resultSet.getInt(1))
                   yield (counts.toList, next)).guarantee(release)
               }
        added <- rows
      yield
        assertEquals(got._1, want)
        assertEquals(got._2, 3, "the next statement read a result of the batch")
        assertEquals(added, 2)
    }
  }

  test("a batch on a CallableStatement with registered output parameters is refused") {
    procedures.use { _ =>
      connect
        .flatMap {
          case (connection, release) =>
            (for
              statement <- connection.prepareCall("CALL add_row_out(?, ?)")
              _         <- statement.setInt(1, 1)
              _         <- statement.setInt(2, 0)
              _         <- statement.registerOutParameter(2, java.sql.Types.INTEGER)
              _         <- statement.addBatch()
              result    <- statement.executeLargeBatch().attempt
            yield result).guarantee(release)
        }
        .map {
          case Left(error) => assert(error.getMessage.contains("OUTPUT parameters"), error.getMessage)
          case other       => fail(s"expected the batch to be refused, got $other")
        }
    }
  }

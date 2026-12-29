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
 * Tests that a batch which turns on the execution of several statements per query turns it off again even when the
 * batch fails, and that a failed batch is cleared.
 *
 * Regression guard for the finding that the option was switched off only after a successful batch, so a batch that
 * failed on, for example, a duplicate key left the connection accepting several statements in one query, and the pool
 * then lent it out like that. As in MySQL Connector/J, which switches the option off and clears the batch in a
 * `finally` block, both happen whatever the outcome.
 */
abstract class BatchMultiStatementsTestBase extends CatsEffectSuite:

  /** Opens a connection to the server under test, with server-side prepared statements when asked. */
  def connect(useServerPrepStmts: Boolean): IO[(Connection[IO], IO[Unit])]

  private def withTable[A](useServerPrepStmts: Boolean)(f: Connection[IO] => IO[A]): IO[A] =
    connect(useServerPrepStmts).flatMap {
      case (connection, release) =>
        (connection.createStatement().flatMap { statement =>
          statement.executeUpdate("CREATE TEMPORARY TABLE batch_multi_statements (id INT PRIMARY KEY)") *>
            statement.executeUpdate("INSERT INTO batch_multi_statements VALUES (1), (2)")
        } *> f(connection)).guarantee(release)
    }

  private def assertSingleStatementsOnly(connection: Connection[IO]): IO[Unit] =
    connection
      .createStatement()
      .flatMap(_.executeQuery("SELECT 1; SELECT 2"))
      .attempt
      .map(result => assert(result.isLeft, "the connection still runs several statements in one query"))

  test("a failed Statement batch turns multiple statements off and is cleared") {
    withTable(useServerPrepStmts = false) { connection =>
      for
        statement <- connection.createStatement()
        _         <- statement.addBatch("UPDATE batch_multi_statements SET id = 3 WHERE id = 1")
        _         <- statement.addBatch("UPDATE batch_multi_statements SET id = 2 WHERE id = 3")
        failed    <- statement.executeBatch().attempt
        _         <- assertSingleStatementsOnly(connection)
        again     <- statement.executeBatch()
      yield
        assert(failed.isLeft, "the batch was expected to fail on the duplicate key")
        assertEquals(again.toList, Nil, "the failed batch was left to be sent again")
    }
  }

  test("a failed PreparedStatement batch turns multiple statements off and is cleared") {
    withTable(useServerPrepStmts = false) { connection =>
      for
        statement <- connection.prepareStatement("UPDATE batch_multi_statements SET id = ? WHERE id = ?")
        _         <- statement.setInt(1, 2) *> statement.setInt(2, 1) *> statement.addBatch()
        failed    <- statement.executeBatch().attempt
        _         <- assertSingleStatementsOnly(connection)
        again     <- statement.executeBatch()
      yield
        assert(failed.isLeft, "the batch was expected to fail on the duplicate key")
        assertEquals(again.toList, Nil, "the failed batch was left to be sent again")
    }
  }

  test("a failed server-side PreparedStatement batch turns multiple statements off and is cleared") {
    withTable(useServerPrepStmts = true) { connection =>
      for
        statement <- connection.prepareStatement("UPDATE batch_multi_statements SET id = ? WHERE id = ?")
        _         <- statement.setInt(1, 2) *> statement.setInt(2, 1) *> statement.addBatch()
        failed    <- statement.executeBatch().attempt
        _         <- assertSingleStatementsOnly(connection)
        again     <- statement.executeBatch()
      yield
        assert(failed.isLeft, "the batch was expected to fail on the duplicate key")
        assertEquals(again.toList, Nil, "the failed batch was left to be sent again")
    }
  }

  test("a failed multi-row INSERT batch is cleared") {
    withTable(useServerPrepStmts = false) { connection =>
      for
        statement <- connection.prepareStatement("INSERT INTO batch_multi_statements (id) VALUES (?)")
        _         <- statement.setInt(1, 1) *> statement.addBatch()
        failed    <- statement.executeBatch().attempt
        again     <- statement.executeBatch()
      yield
        assert(failed.isLeft, "the batch was expected to fail on the duplicate key")
        assertEquals(again.toList, Nil, "the failed batch was left to be sent again")
    }
  }

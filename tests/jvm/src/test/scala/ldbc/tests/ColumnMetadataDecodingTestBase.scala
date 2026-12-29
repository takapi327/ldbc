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
 * Tests that result set metadata is read with the field widths the protocol defines, against the real server.
 *
 * Regression guard for the finding that the column count was read as one byte, the lengths of the strings in a column
 * definition as one byte each, the column flags as one byte, the column length as a signed integer, and the counts in
 * the response to a prepare as signed 16-bit integers. Past 250 columns, past 250 bytes of column name or past 32,767
 * placeholders the client misread the response and every later command read the previous one's. As in MySQL
 * Connector/J, counts and string lengths are length-encoded integers and fixed-width fields are unsigned.
 */
abstract class ColumnMetadataDecodingTestBase extends CatsEffectSuite:

  /** Opens a connection to the server under test, with server-side prepared statements when asked. */
  def connect(useServerPrepStmts: Boolean): IO[(Connection[IO], IO[Unit])]

  private def withConnection[A](useServerPrepStmts: Boolean)(f: Connection[IO] => IO[A]): IO[A] =
    connect(useServerPrepStmts).flatMap {
      case (connection, release) => f(connection).guarantee(release)
    }

  private def nextIsThree(connection: Connection[IO]): IO[Unit] =
    connection
      .createStatement()
      .flatMap(_.executeQuery("SELECT 3"))
      .flatMap(resultSet => resultSet.next() *> resultSet.getInt(1))
      .map(value => assertEquals(value, 3, "the next statement read the previous one's response"))

  test("a result set of 251 columns is read in full") {
    val sql = (1 to 251).map(i => s"$i AS c$i").mkString("SELECT ", ", ", "")
    withConnection(useServerPrepStmts = false) { connection =>
      for
        resultSet <- connection.createStatement().flatMap(_.executeQuery(sql))
        metadata  <- resultSet.getMetaData()
        _         <- resultSet.next()
        last      <- resultSet.getInt(251)
        _         <- nextIsThree(connection)
      yield
        assertEquals(metadata.getColumnCount(), 251)
        assertEquals(last, 251)
    }
  }

  test("a column name longer than 250 bytes is read in full") {
    val alias = "あ" * 84
    withConnection(useServerPrepStmts = false) { connection =>
      for
        resultSet <- connection.createStatement().flatMap(_.executeQuery(s"SELECT 1 AS `$alias`, 2 AS after_it"))
        metadata  <- resultSet.getMetaData()
        _         <- resultSet.next()
        second    <- resultSet.getInt(2)
        _         <- nextIsThree(connection)
      yield
        assertEquals(alias.getBytes("UTF-8").length, 252)
        assertEquals(metadata.getColumnLabel(1), alias)
        assertEquals(metadata.getColumnLabel(2), "after_it")
        assertEquals(second, 2)
    }
  }

  test("column flags beyond the first byte and the length of a LONGTEXT column are read") {
    withConnection(useServerPrepStmts = false) { connection =>
      for
        statement <- connection.createStatement()
        _         <- statement.executeUpdate(
               "CREATE TEMPORARY TABLE column_metadata_decoding (id INT AUTO_INCREMENT PRIMARY KEY, body LONGTEXT)"
             )
        resultSet <- statement.executeQuery("SELECT id, body FROM column_metadata_decoding")
        metadata  <- resultSet.getMetaData()
      yield
        assert(metadata.isAutoIncrement(1), "AUTO_INCREMENT is carried in the second byte of the column flags")
        assertEquals(metadata.getColumnDisplaySize(2), Int.MaxValue, "a LONGTEXT column is 4,294,967,295 bytes long")
    }
  }

  test("a server-side prepared statement with more than 32,767 placeholders is prepared and executed") {
    val count = 32768
    val sql   = s"SELECT COUNT(*) FROM (SELECT 1) AS t WHERE 1 IN (${ List.fill(count)("?").mkString(", ") })"
    withConnection(useServerPrepStmts = true) { connection =>
      for
        statement <- connection.prepareStatement(sql)
        _         <- (1 to count).toList.foldLeft(IO.unit)((acc, i) => acc *> statement.setInt(i, 1))
        resultSet <- statement.executeQuery()
        _         <- resultSet.next()
        value     <- resultSet.getInt(1)
        _         <- nextIsThree(connection)
      yield assertEquals(value, 1)
    }
  }

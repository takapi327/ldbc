/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.syntax.all.*

import cats.effect.IO

import munit.CatsEffectSuite

import ldbc.sql.Connection

import ldbc.catseffect.concurrentIO
import ldbc.mysql.{ MySQLConfig, MySQLDataSource }
import ldbc.net.SSL

/**
 * Tests which statements a batch accepts. As MySQL Connector/J decides with `QueryInfo.getQueryReturnType`, a batch
 * takes any statement that does not produce a result set, judged by its first keyword after comments: `REPLACE`, a
 * statement that starts with a comment and `WITH ... UPDATE` are accepted, and `SELECT` is refused. Only `INSERT`,
 * `UPDATE`, `DELETE` and `CALL`, written without a leading comment, used to be accepted.
 */
class BatchStatementKindsTest extends CatsEffectSuite:

  private def connect(useServerPrepStmts: Boolean): IO[(Connection[IO], IO[Unit])] =
    MySQLDataSource
      .fromConfig[IO](
        MySQLConfig.default
          .setHost("127.0.0.1")
          .setPort(13306)
          .setUser("ldbc")
          .setPassword("password")
          .setDatabase("connector_test")
          .setSSL(SSL.Trusted)
          .setUseServerPrepStmts(useServerPrepStmts)
      )
      .getConnection

  private def withTable[A](useServerPrepStmts: Boolean)(f: Connection[IO] => IO[A]): IO[A] =
    connect(useServerPrepStmts).flatMap {
      case (connection, release) =>
        (connection.createStatement().flatMap { statement =>
          statement.executeUpdate("CREATE TEMPORARY TABLE batch_kinds (id INT PRIMARY KEY, v VARCHAR(8))") *>
            statement.executeUpdate("INSERT INTO batch_kinds VALUES (1, 'a'), (2, 'b')")
        } *> f(connection)).guarantee(release)
    }

  private def rows(connection: Connection[IO]): IO[List[(Int, String)]] =
    connection.createStatement().flatMap(_.executeQuery("SELECT id, v FROM batch_kinds ORDER BY id")).flatMap {
      resultSet =>
        def loop(acc: List[(Int, String)]): IO[List[(Int, String)]] =
          resultSet.next().flatMap {
            case true  => (resultSet.getInt(1), resultSet.getString(2)).tupled.flatMap(row => loop(row :: acc))
            case false => IO.pure(acc.reverse)
          }
        loop(Nil)
    }

  private def batch(connection: Connection[IO], sql: String, rows: List[(Int, String)]): IO[Array[Int]] =
    connection.prepareStatement(sql).flatMap { statement =>
      rows.traverse_ {
        case (id, v) => statement.setInt(1, id) *> statement.setString(2, v) *> statement.addBatch()
      } *> statement.executeBatch()
    }

  for useServerPrepStmts <- List(false, true) do
    val kind = if useServerPrepStmts then "server-side" else "client-side"

    test(s"a $kind batch of REPLACE statements is run") {
      withTable(useServerPrepStmts) { connection =>
        batch(connection, "REPLACE INTO batch_kinds (id, v) VALUES (?, ?)", List(2 -> "B", 3 -> "c")) *> rows(
          connection
        )
      }.map(assertEquals(_, List(1 -> "a", 2 -> "B", 3 -> "c")))
    }

    test(s"a $kind batch of statements that start with a comment is run") {
      withTable(useServerPrepStmts) { connection =>
        batch(connection, "/* bulk */ INSERT INTO batch_kinds (id, v) VALUES (?, ?)", List(3 -> "c", 4 -> "d")) *>
          rows(connection)
      }.map(assertEquals(_, List(1 -> "a", 2 -> "b", 3 -> "c", 4 -> "d")))
    }

    test(s"a $kind batch of WITH ... UPDATE statements is run") {
      withTable(useServerPrepStmts) { connection =>
        connection
          .prepareStatement("WITH target AS (SELECT ? AS id) UPDATE batch_kinds JOIN target USING (id) SET v = ?")
          .flatMap { statement =>
            statement.setInt(1, 1) *> statement.setString(2, "A") *> statement.addBatch() *>
              statement.setInt(1, 2) *> statement.setString(2, "B") *> statement.addBatch() *>
              statement.executeBatch()
          } *> rows(connection)
      }.map(assertEquals(_, List(1 -> "A", 2 -> "B")))
    }

    test(s"a $kind batch of SELECT statements is refused as in MySQL Connector/J") {
      withTable(useServerPrepStmts) { connection =>
        connection
          .prepareStatement("SELECT v FROM batch_kinds WHERE id = ?")
          .flatMap(statement => statement.setInt(1, 1) *> statement.addBatch() *> statement.executeBatch())
          .attempt
      }.map {
        case Left(error) => assert(error.getMessage.contains("produce result sets"), error.getMessage)
        case Right(_)    => fail("a batch of SELECT statements should be refused")
      }
    }

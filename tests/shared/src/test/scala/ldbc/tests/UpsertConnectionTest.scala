/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.*

import ldbc.dsl.*
import ldbc.dsl.codec.Codec

import ldbc.statement.TableQuery as AbstractTableQuery

import ldbc.query.builder.Table

import ldbc.catseffect.concurrentIO
import ldbc.catseffect.Connector as MysqlConnector
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL as MysqlSSL
import ldbc.Connector

/**
 * Runs the upserts, `INSERT IGNORE` and `REPLACE` of the query builder against MySQL and MariaDB, each with the entry
 * point of its dialect, to check that the servers accept the SQL rendered for them.
 */
class UpsertConnectionTest extends munit.CatsEffectSuite:

  case class Counter(id: Long, name: String, hits: Int) derives Codec, Table
  case class Seed(id: Long, name: String, hits: Int) derives Codec, Table

  private type Query[T] = AbstractTableQuery[Table[T], Table.Opt[T]]

  private val mariaDB10Port: Int = sys.env.getOrElse("MARIADB_10_PORT", "13308").toInt
  private val mariaDB11Port: Int = sys.env.getOrElse("MARIADB_11_PORT", "13309").toInt

  private def connector(port: Int, ssl: Boolean): Connector[IO] =
    val datasource = MySQLDataSource
      .build[IO](MySQLTestConfig.host, port, MySQLTestConfig.user)
      .setPassword(MySQLTestConfig.password)
      .setDatabase("connector_test")
    MysqlConnector.fromDataSource(if ssl then datasource.setSSL(MysqlSSL.Trusted) else datasource)

  private def scenario(counter: Query[Counter], seed: Query[Seed]): DBIO[List[Counter]] =
    for
      _ <-
        sql"CREATE TEMPORARY TABLE counter (id BIGINT PRIMARY KEY, name VARCHAR(32) NOT NULL, hits INT NOT NULL)".update
      _ <- sql"CREATE TEMPORARY TABLE seed (id BIGINT PRIMARY KEY, name VARCHAR(32) NOT NULL, hits INT NOT NULL)".update
      _ <- (counter += Counter(1L, "a", 1)).update
      _ <- (counter += Counter(1L, "b", 5))
             .onDuplicateKeyUpdate((c, incoming) => (c.hits := c.hits ++ incoming(c.hits), c.name := incoming(c.name)))
             .update
      _ <- (counter += Counter(1L, "z", 0)).onDuplicateKeyUpdate(_.name).update
      _ <- counter.insert((2L, "c", 1)).ignore.update
      _ <- counter.insert((2L, "d", 9)).ignore.update
      _ <- counter.replace((3L, "e", 1)).update
      _ <- counter.replace((3L, "f", 2)).update
      _ <- (seed += Seed(3L, "g", 7)).update
      _ <- counter
             .insertInto(c => (c.id, c.name, c.hits))
             .select(seed.select(s => (s.id, s.name, s.hits)))
             .onDuplicateKeyUpdate(_.hits)
             .update
      rows <- counter.selectAll.orderBy(_.id.asc).query.to[List]
    yield rows

  private val expected = List(Counter(1L, "z", 6), Counter(2L, "c", 1), Counter(3L, "f", 7))

  test(s"MySQL ${ MySQLTestConfig.version } accepts the SQL of the mysql entry point") {
    import ldbc.query.builder.mysql.TableQuery
    assertIO(
      scenario(TableQuery[Counter], TableQuery[Seed]).transaction(connector(MySQLTestConfig.port, ssl = true)),
      expected
    )
  }

  List("10.11" -> mariaDB10Port, "11.4" -> mariaDB11Port).foreach { (version, port) =>
    test(s"MariaDB $version accepts the SQL of the mariadb entry point") {
      import ldbc.query.builder.mariadb.TableQuery
      assertIO(scenario(TableQuery[Counter], TableQuery[Seed]).transaction(connector(port, ssl = false)), expected)
    }
  }

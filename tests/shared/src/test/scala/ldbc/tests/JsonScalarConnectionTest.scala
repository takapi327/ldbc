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
 * Sets every scalar type that the JSON functions take, and looks it up with memberOf, with both client-side and
 * server-side prepared statements, to check that each value is stored as the JSON scalar of the same type. The binary
 * protocol sends a Boolean as the number 1 or 0, which JSON would store as a number.
 */
class JsonScalarConnectionTest extends munit.CatsEffectSuite:

  case class Body(value: String)

  given Codec.Json[Body] = Codec.json[Body](_.value, text => Right(Body(text)))

  case class Item(id: Long, body: Body) derives Codec, Table

  private type Query[T] = AbstractTableQuery[Table[T], Table.Opt[T]]

  private val mariaDB10Port: Int = sys.env.getOrElse("MARIADB_10_PORT", "13308").toInt
  private val mariaDB11Port: Int = sys.env.getOrElse("MARIADB_11_PORT", "13309").toInt

  private def connector(port: Int, ssl: Boolean, useServerPrepStmts: Boolean): Connector[IO] =
    val datasource = MySQLDataSource
      .build[IO](MySQLTestConfig.host, port, MySQLTestConfig.user)
      .setPassword(MySQLTestConfig.password)
      .setDatabase("connector_test")
      .setUseServerPrepStmts(useServerPrepStmts)
    MysqlConnector.fromDataSource(if ssl then datasource.setSSL(MysqlSSL.Trusted) else datasource)

  private def scenario(item: Query[Item]): DBIO[(List[String], List[Long])] =
    for
      _ <- sql"CREATE TEMPORARY TABLE item (id BIGINT PRIMARY KEY, body JSON NOT NULL)".update
      _ <-
        sql"INSERT INTO item VALUES (1, ${ """{"t": false, "f": true}""" }), (2, ${ """{"xs": [true, 7, 8, 1.5, "dark"]}""" })".update
      _ <- item
             .update(i =>
               i.body := i.body
                 .set("$.s", "dark")
                 .set("$.i", 7)
                 .set("$.l", 8L)
                 .set("$.d", 1.5)
                 .set("$.b", BigDecimal("2.5"))
                 .set("$.z", true)
                 .replace("$.t", true)
                 .replace("$.f", false)
             )
             .where(_.id === 1L)
             .update
      values <- item
                  .select(i =>
                    (
                      i.body.extractJson[String]("$.s"),
                      i.body.extractJson[String]("$.i"),
                      i.body.extractJson[String]("$.l"),
                      i.body.extractJson[String]("$.d"),
                      i.body.extractJson[String]("$.b"),
                      i.body.extractJson[String]("$.z"),
                      i.body.extractJson[String]("$.t"),
                      i.body.extractJson[String]("$.f")
                    )
                  )
                  .where(_.id === 1L)
                  .query
                  .unsafe
      members <- item
                   .select(_.id)
                   .where(i =>
                     i.body.memberOf("$.xs", true) && i.body.memberOf("$.xs", 7) && i.body.memberOf("$.xs", 8L) &&
                       i.body.memberOf("$.xs", 1.5) && i.body.memberOf("$.xs", "dark")
                   )
                   .query
                   .to[List]
    yield (values.toList.map(_.toString), members)

  private val expected = (List("\"dark\"", "7", "8", "1.5", "2.5", "true", "true", "false"), List(2L))

  List(false, true).foreach { useServerPrepStmts =>
    val protocol = if useServerPrepStmts then "server-side" else "client-side"

    test(
      s"MySQL ${ MySQLTestConfig.version } stores every scalar as its JSON type with $protocol prepared statements"
    ) {
      import ldbc.query.builder.mysql.TableQuery
      assertIO(
        scenario(TableQuery[Item]).transaction(connector(MySQLTestConfig.port, ssl = true, useServerPrepStmts)),
        expected
      )
    }

    List("10.11" -> mariaDB10Port, "11.4" -> mariaDB11Port).foreach { (version, port) =>
      test(s"MariaDB $version stores every scalar as its JSON type with $protocol prepared statements") {
        import ldbc.query.builder.mariadb.TableQuery
        assertIO(scenario(TableQuery[Item]).transaction(connector(port, ssl = false, useServerPrepStmts)), expected)
      }
    }
  }

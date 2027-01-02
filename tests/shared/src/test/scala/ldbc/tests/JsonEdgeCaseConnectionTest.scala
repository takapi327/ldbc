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
 * The edge cases of the JSON functions against MySQL and MariaDB: an optional String column with asJson, including a
 * NULL row, remove with several paths, and a value at a path that cannot be read as the type asked for.
 */
class JsonEdgeCaseConnectionTest extends munit.CatsEffectSuite:

  case class Body(value: String)

  given Codec.Json[Body] = Codec.json[Body](_.value, text => Right(Body(text)))

  case class Record(id: Long, body: Body, note: Option[String]) derives Codec, Table

  private type Query[T] = AbstractTableQuery[Table[T], Table.Opt[T]]

  private val mariaDB10Port: Int = sys.env.getOrElse("MARIADB_10_PORT", "13308").toInt
  private val mariaDB11Port: Int = sys.env.getOrElse("MARIADB_11_PORT", "13309").toInt

  private def connector(port: Int, ssl: Boolean): Connector[IO] =
    val datasource = MySQLDataSource
      .build[IO](MySQLTestConfig.host, port, MySQLTestConfig.user)
      .setPassword(MySQLTestConfig.password)
      .setDatabase("connector_test")
    MysqlConnector.fromDataSource(if ssl then datasource.setSSL(MysqlSSL.Trusted) else datasource)

  private val create: DBIO[Unit] =
    for
      _ <- sql"CREATE TEMPORARY TABLE record (id BIGINT PRIMARY KEY, body JSON NOT NULL, note JSON NULL)".update
      _ <-
        sql"INSERT INTO record VALUES (1, ${ """{"a": 1, "b": 2, "c": 3, "d": 4, "n": "abc"}""" }, ${ """{"a": "x"}""" }), (2, ${ "{}" }, NULL)".update
    yield ()

  private def scenario(record: Query[Record]): DBIO[(List[Option[String]], List[Option[String]], String)] =
    for
      _      <- create
      before <- record.select(_.note.asJson.extract[Option[String]]("$.a")).orderBy(_.id.asc).query.to[List]
      _      <- record.update(r => r.note := r.note.asJson.set("$.a", "y")).update
      after  <- record.select(_.note.asJson.extract[Option[String]]("$.a")).orderBy(_.id.asc).query.to[List]
      _      <- record.update(r => r.body := r.body.remove("$.a", "$.b", "$.c", "$.n")).where(_.id === 1L).update
      body   <- record.select(_.body.extractJson[String]("$")).where(_.id === 1L).query.unsafe
    yield (before, after, body.replace(" ", ""))

  private def unreadable(record: Query[Record]): DBIO[Int] =
    for
      _     <- create
      value <- record.select(_.body.extract[Int]("$.n")).where(_.id === 1L).query.unsafe
    yield value

  private val expected = (List(Some("x"), None), List(Some("y"), None), """{"d":4}""")

  private def servers: List[(String, Connector[IO], Boolean)] =
    List(
      (s"MySQL ${ MySQLTestConfig.version }", connector(MySQLTestConfig.port, ssl = true), true),
      ("MariaDB 10.11", connector(mariaDB10Port, ssl = false), false),
      ("MariaDB 11.4", connector(mariaDB11Port, ssl = false), false)
    )

  servers.foreach { (name, connector, mysql) =>
    test(s"$name: asJson of an optional String column, with a NULL row, and remove with several paths") {
      val query =
        if mysql then scenario(ldbc.query.builder.mysql.TableQuery[Record])
        else scenario(ldbc.query.builder.mariadb.TableQuery[Record])
      assertIO(query.transaction(connector), expected)
    }

    test(s"$name: a value at a path that cannot be read as the type asked for fails to decode") {
      val query =
        if mysql then unreadable(ldbc.query.builder.mysql.TableQuery[Record])
        else unreadable(ldbc.query.builder.mariadb.TableQuery[Record])
      query.transaction(connector).attempt.map {
        case Left(error: ldbc.sql.SQLException) =>
          assertEquals(error.getSQLState, "22018")
          assert(error.getMessage.contains("Cannot convert column 1 value to the requested type"), error.getMessage)
        case other => fail(s"expected a conversion error, but got $other")
      }
    }
  }

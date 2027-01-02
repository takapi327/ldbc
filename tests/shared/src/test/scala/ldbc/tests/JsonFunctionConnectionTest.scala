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
 * Runs the JSON functions of the query builder against MySQL and MariaDB, to check that both servers accept them and
 * return what the functions describe.
 */
class JsonFunctionConnectionTest extends munit.CatsEffectSuite:

  case class Settings(theme: String)

  given Codec.Json[Settings] = Codec.json[Settings](
    settings => s"""{"theme": "${ settings.theme }"}""",
    text => """"theme"\s*:\s*"([^"]*)"""".r.findFirstMatchIn(text).map(m => Settings(m.group(1))).toRight("no theme")
  )

  case class Document(id: Long, body: Settings, raw: String) derives Codec, Table

  private type Query[T] = AbstractTableQuery[Table[T], Table.Opt[T]]

  private val mariaDB10Port: Int = sys.env.getOrElse("MARIADB_10_PORT", "13308").toInt
  private val mariaDB11Port: Int = sys.env.getOrElse("MARIADB_11_PORT", "13309").toInt

  private def connector(port: Int, ssl: Boolean): Connector[IO] =
    val datasource = MySQLDataSource
      .build[IO](MySQLTestConfig.host, port, MySQLTestConfig.user)
      .setPassword(MySQLTestConfig.password)
      .setDatabase("connector_test")
    MysqlConnector.fromDataSource(if ssl then datasource.setSSL(MysqlSSL.Trusted) else datasource)

  private val body = """{"theme": "東京", "size": 12, "tags": ["a", "b"]}"""

  private case class Result(
    theme:       String,
    size:        Int,
    missing:     Option[String],
    tags:        String,
    large:       List[Long],
    containsTag: List[Long],
    containsDoc: List[Long],
    hasTheme:    List[Long],
    length:      Int,
    tagsLength:  Int,
    updated:     (String, Int, String, Option[String]),
    raw:         String,
    documents:   (Option[String], String, Option[String]),
    overlapping: List[Long],
    members:     List[Long],
    notMembers:  List[Long]
  )

  private def scenario(document: Query[Document]): DBIO[Result] =
    for
      _ <- sql"CREATE TEMPORARY TABLE document (id BIGINT PRIMARY KEY, body JSON NOT NULL, raw JSON NOT NULL)".update
      _ <-
        sql"INSERT INTO document VALUES (1, $body, ${ """{"a": "x"}""" }), (2, ${ """{"theme": "dark", "size": 3}""" }, ${ "{}" })".update
      theme       <- document.select(_.body.extract[String]("$.theme")).where(_.id === 1L).query.unsafe
      size        <- document.select(_.body.extract[Int]("$.size")).where(_.id === 1L).query.unsafe
      missing     <- document.select(_.body.extract[Option[String]]("$.missing")).where(_.id === 1L).query.unsafe
      tags        <- document.select(_.body.extractJson[String]("$.tags")).where(_.id === 1L).query.unsafe
      large       <- document.select(_.id).where(_.body.extract[Int]("$.size") > 10).query.to[List]
      containsTag <- document.select(_.id).where(_.body.contains("\"b\"", "$.tags")).query.to[List]
      containsDoc <- document.select(_.id).where(_.body.contains("""{"theme": "dark"}""")).query.to[List]
      hasTheme    <- document.select(_.id).where(_.body.containsPath("$.tags")).query.to[List]
      length      <- document.select(_.body.length).where(_.id === 1L).query.unsafe
      tagsLength  <- document.select(_.body.length("$.tags")).where(_.id === 1L).query.unsafe
      _           <-
        document
          .update(d => d.body := d.body.set("$.theme", "light").set("$.size", 20).set("$.flag", true).remove("$.tags"))
          .where(_.id === 1L)
          .update
      _       <- document.update(d => d.body := d.body.replace("$.missing", "ignored")).where(_.id === 1L).update
      updated <- document
                   .select(d =>
                     (
                       d.body.extract[String]("$.theme"),
                       d.body.extract[Int]("$.size"),
                       d.body.extractJson[String]("$.flag"),
                       d.body.extract[Option[String]]("$.tags")
                     )
                   )
                   .where(_.id === 1L)
                   .query
                   .unsafe
      _   <- document.update(d => d.raw := d.raw.asJson.set("$.a", "y")).where(_.id === 1L).update
      raw <- document.select(_.raw.asJson.extract[String]("$.a")).where(_.id === 1L).query.unsafe
      _   <- document
             .update(d => d.body := d.body.setJson("$.backup", Settings("夜")).replaceJson("$.missing", Settings("x")))
             .where(_.id === 2L)
             .update
      documents <- document
                     .select(d =>
                       (
                         d.body.extract[Option[String]]("$.backup.theme"),
                         d.body.extractJson[String]("$.backup"),
                         d.body.extract[Option[String]]("$.missing")
                       )
                     )
                     .where(_.id === 2L)
                     .query
                     .unsafe
      _           <- sql"UPDATE document SET raw = ${ """{"tags": ["a", "b"], "ids": [1, 2]}""" } WHERE id = 1".update
      overlapping <- document.select(_.id).where(_.raw.asJson.overlaps("""["b", "c"]""", "$.tags")).query.to[List]
      members     <- document
                   .select(_.id)
                   .where(d => d.raw.asJson.memberOf("$.tags", "a") && d.raw.asJson.memberOf("$.ids", 2))
                   .query
                   .to[List]
      notMembers <- document.select(_.id).where(_.raw.asJson.memberOf("$.ids", "2")).query.to[List]
    yield Result(
      theme,
      size,
      missing,
      tags.replace(" ", ""),
      large,
      containsTag,
      containsDoc,
      hasTheme,
      length,
      tagsLength,
      updated,
      raw,
      documents.copy(_2 = documents._2.replace(" ", "")),
      overlapping,
      members,
      notMembers
    )

  private val expected = Result(
    theme       = "東京",
    size        = 12,
    missing     = None,
    tags        = """["a","b"]""",
    large       = List(1L),
    containsTag = List(1L),
    containsDoc = List(2L),
    hasTheme    = List(1L),
    length      = 3,
    tagsLength  = 2,
    updated     = ("light", 20, "true", None),
    raw         = "y",
    documents   = (Some("夜"), """{"theme":"夜"}""", None),
    overlapping = List(1L),
    members     = List(1L),
    notMembers  = Nil
  )

  test(s"MySQL ${ MySQLTestConfig.version } runs the JSON functions of the query builder") {
    import ldbc.query.builder.mysql.TableQuery
    assertIO(scenario(TableQuery[Document]).transaction(connector(MySQLTestConfig.port, ssl = true)), expected)
  }

  List("10.11" -> mariaDB10Port, "11.4" -> mariaDB11Port).foreach { (version, port) =>
    test(s"MariaDB $version runs the JSON functions of the query builder") {
      import ldbc.query.builder.mariadb.TableQuery
      assertIO(scenario(TableQuery[Document]).transaction(connector(port, ssl = false)), expected)
    }
  }

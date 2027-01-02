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
 * Stores values with `Codec.json` in JSON columns of MySQL and MariaDB, and reads them back, through the query builder
 * and the `sql` interpolator.
 */
class JsonCodecConnectionTest extends munit.CatsEffectSuite:

  case class Settings(theme: String, size: Int)

  given Codec.Json[Settings] = Codec.json[Settings](
    settings => s"""{"theme": "${ settings.theme }", "size": ${ settings.size }}""",
    text =>
      (""""theme"\s*:\s*"([^"]*)"""".r.findFirstMatchIn(text), """"size"\s*:\s*(\d+)""".r.findFirstMatchIn(text)) match
        case (Some(theme), Some(size)) => Right(Settings(theme.group(1), size.group(1).toInt))
        case _                         => Left("the document has no theme or size")
  )

  case class Profile(id: Long, settings: Settings, backup: Option[Settings], raw: String) derives Codec, Table

  private type Query[T] = AbstractTableQuery[Table[T], Table.Opt[T]]

  private val mariaDB10Port: Int = sys.env.getOrElse("MARIADB_10_PORT", "13308").toInt
  private val mariaDB11Port: Int = sys.env.getOrElse("MARIADB_11_PORT", "13309").toInt

  private def connector(port: Int, ssl: Boolean): Connector[IO] =
    val datasource = MySQLDataSource
      .build[IO](MySQLTestConfig.host, port, MySQLTestConfig.user)
      .setPassword(MySQLTestConfig.password)
      .setDatabase("connector_test")
    MysqlConnector.fromDataSource(if ssl then datasource.setSSL(MysqlSSL.Trusted) else datasource)

  private val tokyo = Profile(1L, Settings("東京", 12), None, """{"tags": ["a", "b"]}""")
  private val osaka = Profile(2L, Settings("dark", 14), Some(Settings("light", 10)), "[]")

  private def scenario(profile: Query[Profile]): DBIO[(List[Profile], Option[Settings])] =
    for
      _ <-
        sql"CREATE TEMPORARY TABLE profile (id BIGINT PRIMARY KEY, settings JSON NOT NULL, backup JSON NULL, raw JSON NOT NULL)".update
      _ <- (profile += tokyo).update
      _ <-
        sql"INSERT INTO profile VALUES (${ osaka.id }, ${ osaka.settings }, ${ osaka.backup }, ${ osaka.raw })".update
      rows     <- profile.selectAll.orderBy(_.id.asc).query.to[List]
      settings <- sql"SELECT settings FROM profile WHERE id = ${ 1L }".query[Settings].option
    yield (rows.map(row => row.copy(raw = row.raw.replace(" ", ""))), settings)

  private val expected = (
    List(tokyo.copy(raw = """{"tags":["a","b"]}"""), osaka),
    Some(Settings("東京", 12))
  )

  test(s"MySQL ${ MySQLTestConfig.version } stores and reads values of Codec.json in JSON columns") {
    import ldbc.query.builder.mysql.TableQuery
    assertIO(scenario(TableQuery[Profile]).transaction(connector(MySQLTestConfig.port, ssl = true)), expected)
  }

  List("10.11" -> mariaDB10Port, "11.4" -> mariaDB11Port).foreach { (version, port) =>
    test(s"MariaDB $version stores and reads values of Codec.json in JSON columns") {
      import ldbc.query.builder.mariadb.TableQuery
      assertIO(scenario(TableQuery[Profile]).transaction(connector(port, ssl = false)), expected)
    }
  }

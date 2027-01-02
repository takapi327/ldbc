/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql

import ldbc.fx.concurrentFx
import ldbc.fx.Fx
import ldbc.net.SSL
import ldbc.telemetry.*

/**
 * Reads a JSON column that holds characters outside ASCII. MySQL reports the charset of a JSON column as binary, but
 * the document is always utf8mb4, so it must be read as UTF-8. MariaDB sends JSON as LONGTEXT in utf8mb4.
 */
class JsonColumnCharsetTest extends FTestPlatform:

  given Tracer[Fx] = Tracer.noop[Fx]

  private val document = """{"city": "東京", "emoji": "🍣"}"""

  private def readJsonColumn(port: Int, ssl: SSL, useServerPrepStmts: Boolean): Fx[String] =
    Connection[Fx](
      host               = TestConfig.host,
      port               = port,
      user               = TestConfig.user,
      password           = Some(TestConfig.password),
      database           = Some("connector_test"),
      ssl                = ssl,
      useServerPrepStmts = useServerPrepStmts
    ).use { conn =>
      for
        statement <- conn.createStatement()
        _         <- statement.executeUpdate("CREATE TEMPORARY TABLE json_charset (value JSON)")
        insert    <- conn.prepareStatement("INSERT INTO json_charset VALUES (?)")
        _         <- insert.setString(1, document)
        _         <- insert.executeUpdate()
        select    <- conn.prepareStatement("SELECT JSON_EXTRACT(value, '$.city'), value FROM json_charset")
        result    <- select.executeQuery()
        _         <- result.next()
        city      <- result.getString(1)
        value     <- result.getString(2)
      yield s"$city $value"
    }

  private val expected = """"東京" {"city": "東京", "emoji": "🍣"}"""

  test("MySQL: a JSON column is read as UTF-8 with the text protocol") {
    assertFx(readJsonColumn(TestConfig.port, SSL.Trusted, useServerPrepStmts = false), expected)
  }

  test("MySQL: a JSON column is read as UTF-8 with the binary protocol") {
    assertFx(readJsonColumn(TestConfig.port, SSL.Trusted, useServerPrepStmts = true), expected)
  }

  List("10.11" -> TestConfig.mariaDB10Port, "11.4" -> TestConfig.mariaDB11Port).foreach { (version, port) =>
    test(s"MariaDB $version: a JSON column, which MariaDB sends as LONGTEXT, is read as UTF-8") {
      assertFx(
        readJsonColumn(port, SSL.None, useServerPrepStmts = false).map(_.replace(" ", "")),
        expected.replace(" ", "")
      )
    }

    test(s"MariaDB $version: a JSON column is read as UTF-8 with the binary protocol") {
      assertFx(
        readJsonColumn(port, SSL.None, useServerPrepStmts = true).map(_.replace(" ", "")),
        expected.replace(" ", "")
      )
    }
  }

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import ldbc.dsl.*
import ldbc.dsl.exception.CallSiteTrace

import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL as MysqlSSL
import ldbc.zio.{ concurrentTask, stream }

import zio.Task

class ZStreamQueryTest extends ZioDatabaseSuite:

  private val connector: ldbc.Connector[Task] =
    ldbc.zio.Connector.fromDataSource(
      MySQLDataSource
        .build[Task](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
        .setPassword(MySQLTestConfig.password)
        .setDatabase("world")
        .setSSL(MysqlSSL.None)
        .setUseCursorFetch(true)
        .setAllowPublicKeyRetrieval(true)
    )

  test("A ZStream pulls the rows of a query.") {
    assertF(
      sql"SELECT Name FROM `city`".query[String].stream(connector, 2).take(5).runCollect.map(_.toList),
      List("Kabul", "Qandahar", "Herat", "Mazar-e-Sharif", "Amsterdam")
    )
  }

  test("A failed ZStream records where it was built and run.") {
    val here = summon[CallSite]
    monad.map(
      interceptF[Exception](
        sql"SELECT Name FROM `no_such_table`".query[String].stream(connector).runCollect
      )
    ) { error =>
      val traces = error.getSuppressed.toList.collect { case trace: CallSiteTrace => trace }
      assertEquals(traces.map(_.label), List("stream"))
      traces.foreach { trace =>
        assertEquals(trace.site.file, "ZStreamQueryTest.scala")
        assertEquals(trace.site.line, here.line + 3)
      }
    }
  }

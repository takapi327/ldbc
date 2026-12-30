/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import scala.concurrent.Future

import cats.effect.*

import munit.*

import ldbc.dsl.*
import ldbc.dsl.exception.CallSiteTrace

import ldbc.connector.*

import ldbc.fx.Fx
import ldbc.Connector

import zio.Task

class LdbcStreamQueryTest extends StreamQueryTest[IO] with IODatabaseSuite:

  private val datasource = MySQLDataSource
    .build[IO](host, port, user)
    .setPassword(password)
    .setDatabase(database)
    .setSSL(SSL.None)
    .setUseCursorFetch(true)
    .setAllowPublicKeyRetrieval(true)

  override def connector: Connector[IO] = ldbc.connector.Connector.fromDataSource(datasource)

class MysqlStreamQueryTest extends StreamQueryTest[IO] with IODatabaseSuite:
  import ldbc.catseffect.concurrentIO
  import ldbc.catseffect.Connector as MysqlConnector
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL

  private val datasource = MySQLDataSource
    .build[IO](host, port, user)
    .setPassword(password)
    .setDatabase(database)
    .setSSL(MysqlSSL.None)
    .setUseCursorFetch(true)
    .setAllowPublicKeyRetrieval(true)

  override def connector: Connector[IO] = MysqlConnector.fromDataSource(datasource)

class MysqlFxStreamQueryTest extends StreamQueryTest[Fx] with FxDatabaseSuite:
  import ldbc.fx.concurrentFx
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL
  import ldbc.tests.TestConnector as MysqlConnector

  override def connector: Connector[Fx] =
    MysqlConnector.fromDataSource(
      MySQLDataSource
        .build[Fx](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
        .setPassword(MySQLTestConfig.password)
        .setDatabase("world")
        .setSSL(MysqlSSL.None)
        .setUseCursorFetch(true)
        .setAllowPublicKeyRetrieval(true)
    )

class MysqlFutureStreamQueryTest extends StreamQueryTest[Future] with FutureDatabaseSuite:
  import ldbc.fx.concurrentFx
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL

  override def connector: Connector[Future] =
    ldbc.future.Connector.fromDataSource(
      MySQLDataSource
        .build[Fx](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
        .setPassword(MySQLTestConfig.password)
        .setDatabase("world")
        .setSSL(MysqlSSL.None)
        .setUseCursorFetch(true)
        .setAllowPublicKeyRetrieval(true)
    )

class MysqlZioStreamQueryTest extends StreamQueryTest[Task] with ZioDatabaseSuite:
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL
  import ldbc.zio.concurrentTask

  override def connector: Connector[Task] =
    ldbc.zio.Connector.fromDataSource(
      MySQLDataSource
        .build[Task](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
        .setPassword(MySQLTestConfig.password)
        .setDatabase("world")
        .setSSL(MysqlSSL.None)
        .setUseCursorFetch(true)
        .setAllowPublicKeyRetrieval(true)
    )

trait StreamQueryTest[F[_]] extends DatabaseSuite[F]:

  protected val host:     String = MySQLTestConfig.host
  protected val port:     Int    = MySQLTestConfig.port
  protected val user:     String = MySQLTestConfig.user
  protected val password: String = MySQLTestConfig.password
  protected val database: String = "world"

  def connector: Connector[F]

  test("Stream support test") {
    assertF(
      sql"SELECT Name FROM `city`".query[String].stream.take(5).compile.toList.readOnly(connector),
      List(
        "Kabul",
        "Qandahar",
        "Herat",
        "Mazar-e-Sharif",
        "Amsterdam"
      )
    )
  }

  test("Stream support test with fetchSize") {
    assertF(
      sql"SELECT Name FROM `city`".query[String].stream(2).take(5).compile.toList.readOnly(connector),
      List(
        "Kabul",
        "Qandahar",
        "Herat",
        "Mazar-e-Sharif",
        "Amsterdam"
      )
    )
  }

  test("Stream with negative fetchSize should fail") {
    interceptF[IllegalArgumentException] {
      sql"SELECT Name FROM `city`".query[String].stream(-1).take(1).compile.toList.readOnly(connector)
    }
  }

  test("Stream with zero fetchSize should fail") {
    interceptF[IllegalArgumentException] {
      sql"SELECT Name FROM `city`".query[String].stream(0).take(1).compile.toList.readOnly(connector)
    }
  }

  test("A failed stream records where it was built and where it was run.") {
    val here = summon[CallSite]
    monad.map(
      interceptF[Exception](
        sql"SELECT Name FROM `no_such_table`".query[String].stream.take(1).compile.toList.readOnly(connector)
      )
    ) { error =>
      val traces = error.getSuppressed.toList.collect { case trace: CallSiteTrace => trace }
      assertEquals(traces.map(_.label), List("stream", "readOnly"))
      traces.foreach { trace =>
        assertEquals(trace.site.file, "StreamQueryTest.scala")
        assertEquals(trace.site.line, here.line + 3)
      }
    }
  }

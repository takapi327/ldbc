/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

import ldbc.dsl.*

import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.pool.{ ConnectionPoolConfig, PooledDataSource }
import ldbc.zio.given
import ldbc.zio.Connector

import zio.*
import zio.http.*
import zio.json.*

object Main extends ZIOAppDefault:

  private val datasource = MySQLDataSource
    .build[Task]("localhost", 13306, "ldbc")
    .setPassword("password")
    .setDatabase("world")
    .setSSL(SSL.Trusted)

  private val poolConfig = ConnectionPoolConfig(minConnections = 5, maxConnections = 10)

  private val connectorLayer: ZLayer[Any, Throwable, ldbc.Connector[Task]] =
    ZLayer.scoped {
      ZIO
        .acquireRelease(PooledDataSource.fromDataSource[Task](poolConfig, datasource).allocatedCase)(_._2.orDie)
        .map((pool, _) => Connector.fromDataSource(pool))
    }

  private val routes = Routes(
    Method.GET / Root               -> handler(Response.text("Hello, World!")),
    Method.GET / Root / "countries" -> handler {
      for
        connector <- ZIO.service[ldbc.Connector[Task]]
        countries <- sql"SELECT Name FROM country".query[String].to[List].readOnly(connector)
      yield Response.json(countries.toJson)
    }.catchAll { error =>
      handler(Response.json(Map("error" -> error.getMessage).toJson))
    }
  )

  override def run =
    Server
      .serve(routes)
      .provide(
        Server.default,
        connectorLayer
      )

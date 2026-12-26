/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

import cats.effect.*

import org.typelevel.otel4s.oteljava.OtelJava

import ldbc.dsl.*

import ldbc.catseffect.{ *, given }
import ldbc.mysql.MySQLDataSource
import ldbc.otel4s.Otel4sTelemetry

import io.opentelemetry.api.GlobalOpenTelemetry

object Main extends IOApp.Simple:

  private val serviceName = "ldbc-otel-example"

  private val dataSource = MySQLDataSource
    .build[IO]("127.0.0.1", 13307, "ldbc")
    .setPassword("password")
    .setDatabase("world")

  private def resource: Resource[IO, ldbc.Connector[IO]] =
    for
      otel <- Resource
                .eval(IO.delay(GlobalOpenTelemetry.get))
                .evalMap(OtelJava.fromJOpenTelemetry[IO])
      tracer <- Resource.eval(Otel4sTelemetry.tracerProvider(otel.tracerProvider).tracer(serviceName).get)
    yield Connector.fromDataSource(dataSource.setTracer(tracer))

  override def run: IO[Unit] =
    resource.use { conn =>
      sql"SELECT name FROM city".query[String].to[List].readOnly(conn).flatMap { cities =>
        IO.println(cities)
      }
    }

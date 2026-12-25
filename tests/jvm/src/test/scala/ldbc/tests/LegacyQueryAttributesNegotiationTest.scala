/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.IO

import org.typelevel.otel4s.trace.Tracer

import ldbc.sql.Connection

import ldbc.connector.{ MySQLConfig, MySQLDataSource }

/** [[QueryAttributesNegotiationTestBase]] for the legacy `ldbc-connector`. */
class LegacyQueryAttributesNegotiationTest extends QueryAttributesNegotiationTestBase:

  given Tracer[IO] = Tracer.noop[IO]
  override def connect(port: Int, useCursorFetch: Boolean): IO[(Connection[IO], IO[Unit])] =
    MySQLDataSource
      .fromConfig[IO](
        MySQLConfig.default
          .setHost("127.0.0.1")
          .setPort(port)
          .setUser("ldbc")
          .setPassword("password")
          .setDatabase("connector_test")
          .setAllowPublicKeyRetrieval(true)
          .setUseServerPrepStmts(true)
          .setUseCursorFetch(useCursorFetch)
      )
      .getConnection

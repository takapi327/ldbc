/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.IO

import org.typelevel.otel4s.trace.Tracer

import ldbc.sql.Connection

import ldbc.connector.{ MySQLConfig, MySQLDataSource, SSL }

/** [[ColumnMetadataDecodingTestBase]] for the legacy `ldbc-connector`. */
class LegacyColumnMetadataDecodingTest extends ColumnMetadataDecodingTestBase:

  given Tracer[IO] = Tracer.noop[IO]

  override def connect(useServerPrepStmts: Boolean): IO[(Connection[IO], IO[Unit])] =
    MySQLDataSource
      .fromConfig[IO](
        MySQLConfig.default
          .setHost("127.0.0.1")
          .setPort(13306)
          .setUser("ldbc")
          .setPassword("password")
          .setDatabase("connector_test")
          .setSSL(SSL.Trusted)
          .setUseServerPrepStmts(useServerPrepStmts)
          .setMaxAllowedPacket(MySQLConfig.MAX_PACKET_SIZE)
      )
      .getConnection

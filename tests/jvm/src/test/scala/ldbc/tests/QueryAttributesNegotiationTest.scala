/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.IO

import ldbc.sql.Connection

import ldbc.catseffect.concurrentIO
import ldbc.mysql.{ MySQLConfig, MySQLDataSource }

/** [[QueryAttributesNegotiationTestBase]] for `ldbc-mysql`. */
class QueryAttributesNegotiationTest extends QueryAttributesNegotiationTestBase:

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

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit.munit

import cats.effect.IO

import ldbc.connector.{ MySQLDataSource, SSL }

/** Runs [[RollbackHandlerTestBase]] on [[LdbcSuite]] over the legacy `ldbc-connector`. */
class LegacyRollbackHandlerTest extends LdbcSuite, RollbackHandlerTestBase[IO]:

  override def table: String = "ldbc_rollback_handler_legacy"

  override def dataSource: MySQLDataSource[IO, Unit] =
    MySQLDataSource
      .build[IO](host, port, "ldbc")
      .setPassword("password")
      .setDatabase("connector_test")
      .setSSL(SSL.Trusted)

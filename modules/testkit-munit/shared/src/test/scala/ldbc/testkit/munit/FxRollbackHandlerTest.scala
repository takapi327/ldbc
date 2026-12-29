/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit.munit

import scala.concurrent.Future

import ldbc.future.toFuture
import ldbc.future.FxInstances.given
import ldbc.fx.{ Fx, given }
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL

/**
 * Runs [[RollbackHandlerTestBase]] on [[LdbcFunSuite]] with `Fx` over `ldbc-mysql`, the effect
 * `ldbc-future` runs its programs in.
 */
class FxRollbackHandlerTest extends LdbcFunSuite[Fx], RollbackHandlerTestBase[Fx]:

  override def table: String = "ldbc_rollback_handler_mysql_fx"

  override def unsafeToFuture[A](fa: Fx[A]): Future[A] = toFuture(fa)

  override def dataSource: MySQLDataSource[Fx, Unit] =
    MySQLDataSource
      .build[Fx](host, port, "ldbc")
      .setPassword("password")
      .setDatabase("connector_test")
      .setSSL(SSL.Trusted)

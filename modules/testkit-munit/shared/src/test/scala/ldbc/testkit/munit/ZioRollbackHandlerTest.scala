/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit.munit

import scala.concurrent.Future

import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.zio.given

import zio.{ Runtime, Task, Unsafe }

/** Runs [[RollbackHandlerTestBase]] on [[LdbcFunSuite]] with ZIO's `Task` over `ldbc-mysql`. */
class ZioRollbackHandlerTest extends LdbcFunSuite[Task], RollbackHandlerTestBase[Task]:

  override def table: String = "ldbc_rollback_handler_mysql_zio"

  override def unsafeToFuture[A](fa: Task[A]): Future[A] =
    Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.runToFuture(fa))

  override def dataSource: MySQLDataSource[Task, Unit] =
    MySQLDataSource
      .build[Task](host, port, "ldbc")
      .setPassword("password")
      .setDatabase("connector_test")
      .setSSL(SSL.Trusted)

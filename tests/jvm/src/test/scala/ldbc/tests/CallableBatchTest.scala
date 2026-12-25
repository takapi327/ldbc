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
import ldbc.net.SSL

/** [[CallableBatchTestBase]] for `ldbc-mysql`. */
class CallableBatchTest extends CallableBatchTestBase:

  override val database: String = "ldbc_tmp_callable_batch_mysql"

  override def connect: IO[(Connection[IO], IO[Unit])] =
    MySQLDataSource
      .fromConfig[IO](
        MySQLConfig.default
          .setHost("127.0.0.1")
          .setPort(13306)
          .setUser("ldbc")
          .setPassword("password")
          .setDatabase(database)
          .setSSL(SSL.Trusted)
      )
      .getConnection

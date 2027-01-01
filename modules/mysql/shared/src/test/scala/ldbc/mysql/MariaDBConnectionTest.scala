/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql

import ldbc.sql.Connection as SQLConnection

import ldbc.fx.concurrentFx
import ldbc.fx.Fx
import ldbc.telemetry.*

class MariaDBConnectionTest extends FTestPlatform:

  given Tracer[Fx] = Tracer.noop[Fx]

  private def connection(port: Int) = Connection[Fx](
    host     = TestConfig.host,
    port     = port,
    user     = TestConfig.user,
    password = Some(TestConfig.password),
    database = Some("connector_test")
  )

  List(("10.11", TestConfig.mariaDB10Port, 10, 11), ("11.4", TestConfig.mariaDB11Port, 11, 4)).foreach {
    (version, port, major, minor) =>
      test(s"MariaDB $version: the database metadata reports MariaDB and its actual version") {
        assertFxBoolean(connection(port).use { conn =>
          for metaData <- conn.getMetaData()
          yield metaData.getDatabaseProductName() == "MariaDB" &&
            metaData.getDatabaseMajorVersion() == major &&
            metaData.getDatabaseMinorVersion() == minor &&
            metaData.getDatabaseProductVersion().startsWith(version + ".")
        })
      }

      test(s"MariaDB $version: a connection can be made and runs a query") {
        assertFxBoolean(connection(port).use { conn =>
          for
            statement <- conn.createStatement()
            result    <- statement.executeQuery("SELECT 1")
            _         <- result.next()
            value     <- result.getInt(1)
          yield value == 1
        })
      }

      test(s"MariaDB $version: the transaction isolation level can be read and changed") {
        assertFxBoolean(connection(port).use { conn =>
          for
            initial <- conn.getTransactionIsolation()
            _       <- conn.setTransactionIsolation(SQLConnection.TRANSACTION_READ_COMMITTED)
            changed <- conn.getTransactionIsolation()
          yield initial == SQLConnection.TRANSACTION_REPEATABLE_READ && changed == SQLConnection.TRANSACTION_READ_COMMITTED
        })
      }
  }

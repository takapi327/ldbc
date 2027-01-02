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

  private def connection(port: Int, useServerPrepStmts: Boolean = false) = Connection[Fx](
    host               = TestConfig.host,
    port               = port,
    user               = TestConfig.user,
    password           = Some(TestConfig.password),
    database           = Some("connector_test"),
    useServerPrepStmts = useServerPrepStmts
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

      test(s"MariaDB $version: a server-side prepared statement binds parameters and reads the result") {
        assertFx(
          connection(port, useServerPrepStmts = true).use { conn =>
            for
              statement <- conn.prepareStatement("SELECT ?, ?")
              _         <- statement.setInt(1, 42)
              _         <- statement.setString(2, "東京")
              result    <- statement.executeQuery()
              _         <- result.next()
              number    <- result.getInt(1)
              text      <- result.getString(2)
            yield (number, text)
          },
          (42, "東京")
        )
      }

      test(s"MariaDB $version: server-side prepared statements insert rows and read them back") {
        assertFx(
          connection(port, useServerPrepStmts = true).use { conn =>
            for
              create <- conn.createStatement()
              _      <-
                create.executeUpdate(
                  "CREATE TEMPORARY TABLE prepared_rows (id BIGINT PRIMARY KEY, name VARCHAR(32), amount DECIMAL(10, 2), created DATETIME)"
                )
              insert <- conn.prepareStatement("INSERT INTO prepared_rows VALUES (?, ?, ?, ?)")
              _      <- insert.setLong(1, 1L)
              _      <- insert.setString(2, "Tokyo")
              _      <- insert.setBigDecimal(3, BigDecimal("12.50"))
              _      <- insert.setTimestamp(4, java.time.LocalDateTime.of(2027, 1, 2, 3, 4, 5))
              _      <- insert.executeUpdate()
              _      <- insert.setLong(1, 2L)
              _      <- insert.setNull(2, ldbc.sql.Types.VARCHAR)
              _      <- insert.setBigDecimal(3, BigDecimal("0.00"))
              _      <- insert.setTimestamp(4, java.time.LocalDateTime.of(2027, 1, 2, 3, 4, 5))
              _      <- insert.executeUpdate()
              select <-
                conn.prepareStatement("SELECT id, name, amount, created FROM prepared_rows WHERE id >= ? ORDER BY id")
              _       <- select.setLong(1, 1L)
              result  <- select.executeQuery()
              _       <- result.next()
              id1     <- result.getLong(1)
              name1   <- result.getString(2)
              amount1 <- result.getBigDecimal(3)
              created <- result.getTimestamp(4)
              _       <- result.next()
              id2     <- result.getLong(1)
              name2   <- result.getString(2)
            yield ((id1, name1, amount1, created), (id2, name2))
          },
          ((1L, "Tokyo", BigDecimal("12.50"), java.time.LocalDateTime.of(2027, 1, 2, 3, 4, 5)), (2L, null))
        )
      }
  }

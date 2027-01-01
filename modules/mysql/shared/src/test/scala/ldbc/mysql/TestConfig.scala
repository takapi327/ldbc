/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql

object TestConfig:
  val host:     String = sys.env.getOrElse("MYSQL_HOST", "127.0.0.1")
  val port:     Int    = sys.env.getOrElse("MYSQL_PORT", "13306").toInt
  val user:     String = "ldbc"
  val password: String = "password"

  val version:         String  = sys.env.getOrElse("MYSQL_VERSION", "9.6.0")
  val majorVersion:    Int     = version.split('.').headOption.flatMap(_.toIntOption).getOrElse(9)
  val isMySql9OrLater: Boolean = majorVersion >= 9

  /** MariaDB 10.11 LTS, which only has the old name `tx_isolation` for the isolation level. */
  val mariaDB10Port: Int = sys.env.getOrElse("MARIADB_10_PORT", "13308").toInt

  /** MariaDB 11.4 LTS, which also has the name `transaction_isolation`. */
  val mariaDB11Port: Int = sys.env.getOrElse("MARIADB_11_PORT", "13309").toInt

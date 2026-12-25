/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.IO

import ldbc.connector.{ MySQLConfig, MySQLDataSource }
import ldbc.connector.exception.PacketTooBigException

/** Runs [[GreetingFramingTestBase]] against the legacy `ldbc-connector`. */
class LegacyGreetingFramingTest extends GreetingFramingTestBase:

  private def source(port: Int): MySQLDataSource[IO, Unit] =
    MySQLDataSource.fromConfig[IO](
      MySQLConfig.default
        .setHost("127.0.0.1")
        .setPort(port)
        .setUser("ldbc")
        .setPassword("password")
        .setDatabase("connector_test")
        .setAllowPublicKeyRetrieval(true)
    )

  override def selectOne(port: Int): IO[Int] =
    source(port).getConnection.flatMap {
      case (connection, release) =>
        connection
          .createStatement()
          .flatMap(_.executeQuery("SELECT 1"))
          .flatMap(resultSet => resultSet.next() *> resultSet.getInt(1))
          .guarantee(release)
    }

  override def connect(port: Int, maxAllowedPacket: Int): IO[Unit] =
    source(port).setMaxAllowedPacket(maxAllowedPacket).getConnection.flatMap(_._2)

  override def errorCode(error: Throwable): Option[Int] = error match
    case e: ldbc.connector.exception.SQLException => Some(e.getErrorCode).filter(_ != 0)
    case _                                        => None

  override def sqlState(error: Throwable): Option[String] = error match
    case e: ldbc.connector.exception.SQLException => Some(e.getSQLState).filter(_.nonEmpty)
    case _                                        => None

  override def isPacketTooBig(error: Throwable): Boolean = error.isInstanceOf[PacketTooBigException]

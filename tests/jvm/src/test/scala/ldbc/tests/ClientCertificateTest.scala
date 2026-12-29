/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{ Files, Paths }

import cats.effect.IO

import ldbc.sql.Connection

import ldbc.catseffect.concurrentIO
import ldbc.mysql.{ MySQLConfig, MySQLDataSource }
import ldbc.net.{ SSL, TrustSource }

/** Runs [[ClientCertificateTestBase]] against `ldbc-mysql`. */
class ClientCertificateTest extends ClientCertificateTestBase:

  private def currentUser(ssl: SSL): IO[String] =
    MySQLDataSource
      .fromConfig[IO](
        MySQLConfig.default
          .setHost("127.0.0.1")
          .setPort(13306)
          .setUser(user)
          .setPassword(password)
          .setDatabase("connector_test")
          .setSSL(ssl)
      )
      .getConnection
      .flatMap {
        case (connection, release) => select(connection).guarantee(release)
      }

  private def select(connection: Connection[IO]): IO[String] =
    connection
      .createStatement()
      .flatMap(_.executeQuery("SELECT CURRENT_USER()"))
      .flatMap(resultSet => resultSet.next() *> resultSet.getString(1))

  override def currentUserWithoutKeyStore: IO[String] = currentUser(SSL.Trusted)

  override def currentUserWithKeyStore: IO[String] =
    currentUser(SSL.fromKeyStoreFile(keyStore, keyStorePassword.toCharArray, keyStorePassword.toCharArray))

  test("the client certificate of the system key store is presented with a custom trust source") {
    val ca = new String(Files.readAllBytes(Paths.get(getClass.getResource("/ssl/ca.pem").toURI)), UTF_8)
    withSystemKeyStore(currentUser(SSL.Custom(TrustSource.FromPemCerts(ca), verifyHostname = false)))
      .map(assertEquals(_, s"$user@%"))
  }

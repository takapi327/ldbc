/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import cats.effect.IO

import fs2.io.file.Path

import org.typelevel.otel4s.trace.Tracer

import ldbc.connector.{ MySQLConfig, MySQLDataSource, SSL }

/** Runs [[ClientCertificateTestBase]] against the legacy `ldbc-connector`. */
class LegacyClientCertificateTest extends ClientCertificateTestBase:

  given Tracer[IO] = Tracer.noop[IO]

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
        case (connection, release) =>
          connection
            .createStatement()
            .flatMap(_.executeQuery("SELECT CURRENT_USER()"))
            .flatMap(resultSet => resultSet.next() *> resultSet.getString(1))
            .guarantee(release)
      }

  override def currentUserWithoutKeyStore: IO[String] = currentUser(SSL.Trusted)

  override def currentUserWithKeyStore: IO[String] =
    currentUser(
      SSL.fromKeyStoreFile(Path.fromNioPath(keyStore), keyStorePassword.toCharArray, keyStorePassword.toCharArray)
    )

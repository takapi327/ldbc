/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import java.nio.file.{ Path, Paths }

import cats.effect.IO

import munit.CatsEffectSuite

/**
 * Tests that a client certificate is presented to a server that requires one (`REQUIRE X509`), as MySQL
 * Connector/J presents it: from a key store the connection names, or, when it names none, from the JVM's system key
 * store (`javax.net.ssl.keyStore`, `javax.net.ssl.keyStorePassword` and `javax.net.ssl.keyStoreType`), which
 * Connector/J reads for every connection (`fallbackToSystemKeyStore`, enabled by default).
 *
 * The client key store holds `database/ssl/client-cert.pem` and its key, signed by the CA the servers under test
 * trust, and that CA as a trusted certificate, since a key store an ldbc connection names also supplies its trust.
 */
trait ClientCertificateTestBase extends CatsEffectSuite:

  protected val user     = "ldbc_x509_user"
  protected val password = "x509password"

  /** The client key store, a PKCS12 file protected by [[keyStorePassword]]. */
  protected val keyStore: Path = Paths.get(getClass.getResource("/ssl/client-keystore.p12").toURI)

  protected val keyStorePassword = "password"

  /** `SELECT CURRENT_USER()` over TLS without verifying the server, presenting no client certificate of its own. */
  def currentUserWithoutKeyStore: IO[String]

  /** `SELECT CURRENT_USER()` over TLS, presenting the certificate in [[keyStore]]. */
  def currentUserWithKeyStore: IO[String]

  /** Runs `program` while the JVM's system key store is [[keyStore]]. */
  protected def withSystemKeyStore[A](program: IO[A]): IO[A] =
    val keys     = List("javax.net.ssl.keyStore", "javax.net.ssl.keyStorePassword", "javax.net.ssl.keyStoreType")
    val values   = List(keyStore.toString, keyStorePassword, "PKCS12")
    val set      = IO(keys.map(key => key -> Option(System.getProperty(key))))
      .flatTap(_ => IO(keys.zip(values).foreach((key, value) => System.setProperty(key, value))))
    val restore  = (saved: List[(String, Option[String])]) =>
      IO(saved.foreach {
        case (key, Some(value)) => System.setProperty(key, value)
        case (key, None)        => System.clearProperty(key)
      })
    set.bracket(_ => program)(restore)

  private def connectorJ(query: String): IO[String] =
    IO.blocking {
      val connection = java.sql.DriverManager.getConnection(
        s"jdbc:mysql://127.0.0.1:13306/connector_test?sslMode=REQUIRED&$query",
        user,
        password
      )
      try
        val resultSet = connection.createStatement().executeQuery("SELECT CURRENT_USER()")
        resultSet.next()
        resultSet.getString(1)
      finally connection.close()
    }

  private def assertRefused(program: IO[String]): IO[Unit] =
    program.attempt.map {
      case Left(_)     => ()
      case Right(user) => fail(s"the server should have refused a connection without a certificate, but it was $user")
    }

  test("the server refuses MySQL Connector/J without a client certificate") {
    assertRefused(connectorJ("fallbackToSystemKeyStore=false"))
  }

  test("MySQL Connector/J presents the client certificate of the key store it names") {
    connectorJ(
      s"clientCertificateKeyStoreUrl=${ keyStore.toUri }&clientCertificateKeyStoreType=PKCS12&clientCertificateKeyStorePassword=$keyStorePassword"
    ).map(assertEquals(_, s"$user@%"))
  }

  test("MySQL Connector/J presents the client certificate of the system key store when it names none") {
    withSystemKeyStore(connectorJ("")).map(assertEquals(_, s"$user@%"))
  }

  test("the server refuses a connection without a client certificate") {
    assertRefused(currentUserWithoutKeyStore)
  }

  test("the client certificate of the key store the connection names is presented") {
    currentUserWithKeyStore.map(assertEquals(_, s"$user@%"))
  }

  test("the client certificate of the system key store is presented when the connection names none") {
    withSystemKeyStore(currentUserWithoutKeyStore).map(assertEquals(_, s"$user@%"))
  }

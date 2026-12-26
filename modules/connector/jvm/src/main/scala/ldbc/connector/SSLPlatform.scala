/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector

import java.io.{ FileInputStream, InputStream }
import java.net.{ MalformedURLException, Socket as JSocket, URL }
import java.nio.file.Path as JPath
import java.security.cert.X509Certificate
import java.security.KeyStore

import javax.net.ssl.{ KeyManager, KeyManagerFactory, SSLContext, SSLEngine, X509ExtendedTrustManager }

import cats.*

import cats.effect.Resource

import fs2.io.file.Path
import fs2.io.net.tls.TLSContext
import fs2.io.net.Network

private[ldbc] trait SSLPlatform:

  /** Creates a `SSL` from an `SSLContext`. */
  def fromSSLContext(ctx: SSLContext): SSL =
    new SSL:
      override def tlsContext[F[_]: Network](implicit ev: ApplicativeError[F, Throwable]): Resource[F, TLSContext[F]] =
        Resource.pure(Network[F].tlsContext.fromSSLContext(ctx))

  /** Creates an `SSL` from the specified key store file. */
  @deprecated("Use overload that takes an fs2.io.file.Path instead", "0.7.0")
  def fromKeyStoreFile(
    file:          JPath,
    storePassword: Array[Char],
    keyPassword:   Array[Char]
  ): SSL =
    new SSL:
      override def tlsContext[F[_]: Network](implicit ev: ApplicativeError[F, Throwable]): Resource[F, TLSContext[F]] =
        Resource.eval(
          Network[F].tlsContext.fromKeyStoreFile(fs2.io.file.Path.fromNioPath(file), storePassword, keyPassword)
        )

  /** Creates an `SSL` from the specified key store file. */
  def fromKeyStoreFile(
    file:          Path,
    storePassword: Array[Char],
    keyPassword:   Array[Char]
  ): SSL =
    new SSL:
      override def tlsContext[F[_]: Network](implicit ev: ApplicativeError[F, Throwable]): Resource[F, TLSContext[F]] =
        Resource.eval(Network[F].tlsContext.fromKeyStoreFile(file, storePassword, keyPassword))

  /** Creates an `SSL` from the specified class path resource. */
  def fromKeyStoreResource(
    resource:      String,
    storePassword: Array[Char],
    keyPassword:   Array[Char]
  ): SSL =
    new SSL:
      override def tlsContext[F[_]: Network](implicit ev: ApplicativeError[F, Throwable]): Resource[F, TLSContext[F]] =
        Resource.eval(Network[F].tlsContext.fromKeyStoreResource(resource, storePassword, keyPassword))

  /** Creates an `TLSContext` from the specified key store. */
  def fromKeyStore(
    keyStore:    KeyStore,
    keyPassword: Array[Char]
  ): SSL =
    new SSL:
      override def tlsContext[F[_]: Network](implicit ev: ApplicativeError[F, Throwable]): Resource[F, TLSContext[F]] =
        Resource.eval(Network[F].tlsContext.fromKeyStore(keyStore, keyPassword))

  /**
   * The context of [[SSL.Trusted]]: it trusts every server certificate and, as MySQL Connector/J does
   * when the connection names no key store (`fallbackToSystemKeyStore`), presents the client certificate
   * of the JVM's system key store.
   *
   * The key store is `javax.net.ssl.keyStore`, a URL or a file path, protected by
   * `javax.net.ssl.keyStorePassword`, of the type `javax.net.ssl.keyStoreType` (the JDK's default type if
   * unset). As in Connector/J, the properties are read for every connection, and the store password also
   * protects the key.
   */
  private[connector] def trustedTLSContext[F[_]: Network](using
    ae: ApplicativeError[F, Throwable]
  ): Resource[F, TLSContext[F]] =
    Resource.eval(ae.catchNonFatal {
      val context = SSLContext.getInstance("TLS")
      context.init(systemKeyManagers(), Array(trustAll), null)
      Network[F].tlsContext.fromSSLContext(context)
    })

  /** The key managers of the system key store, or `null` to present no client certificate when none is set. */
  private def systemKeyManagers(): Array[KeyManager] =
    Option(java.lang.System.getProperty("javax.net.ssl.keyStore")).filter(_.nonEmpty) match
      case None           => null
      case Some(location) =>
        val password = Option(java.lang.System.getProperty("javax.net.ssl.keyStorePassword"))
          .fold(Array.emptyCharArray)(_.toCharArray)
        val storeType =
          Option(java.lang.System.getProperty("javax.net.ssl.keyStoreType"))
            .filter(_.nonEmpty)
            .getOrElse(KeyStore.getDefaultType)
        val keyStore = KeyStore.getInstance(storeType)
        val in       = openKeyStore(location)
        try keyStore.load(in, password)
        finally in.close()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
        kmf.init(keyStore, password)
        kmf.getKeyManagers

  /** Opens `location` as a URL, or, as Connector/J does when it is not one, as a file path. */
  private def openKeyStore(location: String): InputStream =
    try new URL(location).openStream()
    catch case _: MalformedURLException => new FileInputStream(location)

  /** Trusts every server certificate, as fs2's insecure context does. */
  private val trustAll: X509ExtendedTrustManager = new X509ExtendedTrustManager:
    override def checkClientTrusted(chain: Array[X509Certificate], authType: String):                    Unit = ()
    override def checkServerTrusted(chain: Array[X509Certificate], authType: String):                    Unit = ()
    override def checkClientTrusted(chain: Array[X509Certificate], authType: String, socket: JSocket):   Unit = ()
    override def checkServerTrusted(chain: Array[X509Certificate], authType: String, socket: JSocket):   Unit = ()
    override def checkClientTrusted(chain: Array[X509Certificate], authType: String, engine: SSLEngine): Unit = ()
    override def checkServerTrusted(chain: Array[X509Certificate], authType: String, engine: SSLEngine): Unit = ()
    override def getAcceptedIssuers: Array[X509Certificate] = Array.empty

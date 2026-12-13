/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.pool

import java.util.concurrent.atomic.{ AtomicBoolean, AtomicReference }
import java.util.concurrent.ConcurrentLinkedQueue

import ldbc.sql.*

import ldbc.effect.syntax.*
import ldbc.effect.Sync

/**
 * A [[ldbc.sql.Connection]] proxy handed to pool clients. It delegates every operation to the pooled
 * connection, except `close()`, which returns the connection to the pool via `releaseCallback` rather
 * than actually closing it.
 *
 * As in MySQL Connector/J and HikariCP, a proxy is closed once: only the first `close()` returns the
 * connection, and every later operation fails instead of reaching a connection that may by then belong
 * to the next borrower.
 *
 * @param pooled          the underlying pooled connection
 * @param releaseCallback the action that returns this proxy to the pool
 */
private[pool] class ConnectionProxy[F[_]](
  val pooled:      PooledConnection[F],
  releaseCallback: ConnectionProxy[F] => F[Unit]
)(using F: Sync[F])
  extends Connection[F]:

  private def delegate: Connection[F] = pooled.connection

  private val closed             = new AtomicBoolean(false)
  private val openStatements     = new ConcurrentLinkedQueue[Statement[F]]()
  private val originalAutoCommit = new AtomicReference[Option[Boolean]](None)
  private val originalReadOnly   = new AtomicReference[Option[Boolean]](None)
  private val originalIsolation  = new AtomicReference[Option[Int]](None)
  private val originalCatalog    = new AtomicReference[Option[String]](None)
  private val originalSchema     = new AtomicReference[Option[String]](None)

  /**
   * Runs `fa` against the pooled connection, or fails with SQLSTATE `08003` once the proxy is closed, as HikariCP's
   * closed connection does.
   */
  private def whileOpen[A](fa: => F[A]): F[A] =
    F.delay(closed.get).flatMap { isClosed =>
      if isClosed then F.raiseError(new SQLException("Connection is closed", sqlState = Some("08003")))
      else fa
    }

  private def track[S <: Statement[F]](statement: F[S]): F[S] =
    statement.flatTap(s => F.delay(openStatements.add(s)).void)

  private def remember[A](slot: AtomicReference[Option[A]], current: => F[A]): F[Unit] =
    F.delay(slot.get().isDefined).flatMap { known =>
      if known then F.unit
      else current.flatMap(value => F.delay(slot.compareAndSet(None, Some(value))).void)
    }

  private def restore[A](slot: AtomicReference[Option[A]])(set: A => F[Unit]): F[Unit] =
    F.delay(slot.getAndSet(None)).flatMap {
      case Some(value) => set(value)
      case None        => F.unit
    }

  private def closeStatements: F[Unit] =
    F.delay(Iterator.continually(openStatements.poll()).takeWhile(_ != null).toList).flatMap { statements =>
      statements
        .foldLeft(F.pure(Option.empty[Throwable])) { (acc, statement) =>
          acc.flatMap(first => statement.close().attempt.map(result => first.orElse(result.left.toOption)))
        }
        .flatMap {
          case Some(error) => F.raiseError(error)
          case None        => F.unit
        }
    }

  /**
   * Restores the auto-commit mode the borrower first changed, but only when it now differs, as HikariCP does.
   *
   * Setting the mode is not a no-op on the server: going from `autocommit=0` to `autocommit=1` commits the open
   * transaction. A borrower that started a transaction with SQL instead of `setAutoCommit` leaves the server at
   * `autocommit=0` while the driver still reports the recorded value, and setting that value again would commit the
   * borrower's partial work. Transactions are expected to be controlled through the API, so the transaction itself is
   * not detected; skipping the redundant setter only makes sure that the pool never commits it.
   */
  private def restoreAutoCommit: F[Unit] =
    F.delay(originalAutoCommit.getAndSet(None)).flatMap {
      case Some(original) =>
        delegate
          .getAutoCommit()
          .flatMap(current => if current == original then F.unit else delegate.setAutoCommit(original))
      case None => F.unit
    }

  private[pool] def resetState: F[Unit] =
    for
      _          <- closeStatements
      autoCommit <- delegate.getAutoCommit()
      _          <- if autoCommit then F.unit else delegate.rollback()
      _          <- restoreAutoCommit
      _          <- restore(originalReadOnly)(delegate.setReadOnly)
      _          <- restore(originalIsolation)(delegate.setTransactionIsolation)
      _          <- restore(originalSchema)(delegate.setSchema)
      _          <- restore(originalCatalog)(delegate.setCatalog)
    yield ()

  /**
   * Returns the connection to the pool the first time it is called, and does nothing after that.
   *
   * A borrower may close a connection more than once, for example with `close()` and then the resource finalizer.
   * Returning it each time would hand it back while the next borrower is using it, and lend it out once more.
   */
  override def close(): F[Unit] =
    F.delay(closed.compareAndSet(false, true)).flatMap { first =>
      if first then releaseCallback(this) else F.unit
    }

  override def createStatement(): F[Statement[F]] = whileOpen(track(delegate.createStatement()))

  override def prepareStatement(sql: String): F[PreparedStatement[F]] = whileOpen(track(delegate.prepareStatement(sql)))

  override def prepareCall(sql: String): F[CallableStatement[F]] = whileOpen(track(delegate.prepareCall(sql)))

  override def nativeSQL(sql: String): F[String] = whileOpen(delegate.nativeSQL(sql))

  override def getAutoCommit(): F[Boolean] = whileOpen(delegate.getAutoCommit())

  override def setAutoCommit(autoCommit: Boolean): F[Unit] =
    whileOpen {
      remember(originalAutoCommit, delegate.getAutoCommit()) *> delegate.setAutoCommit(autoCommit)
    }

  override def commit(): F[Unit] = whileOpen(delegate.commit())

  override def rollback(): F[Unit] = whileOpen(delegate.rollback())

  override def getTransactionIsolation(): F[Int] = whileOpen(delegate.getTransactionIsolation())

  override def setTransactionIsolation(level: Int): F[Unit] =
    whileOpen {
      remember(originalIsolation, delegate.getTransactionIsolation()) *> delegate.setTransactionIsolation(level)
    }

  override def isReadOnly: F[Boolean] = whileOpen(delegate.isReadOnly)

  override def setReadOnly(readOnly: Boolean): F[Unit] =
    whileOpen {
      remember(originalReadOnly, delegate.isReadOnly) *> delegate.setReadOnly(readOnly)
    }

  override def getCatalog(): F[String] = whileOpen(delegate.getCatalog())

  override def setCatalog(catalog: String): F[Unit] =
    whileOpen {
      remember(originalCatalog, delegate.getCatalog()) *> delegate.setCatalog(catalog)
    }

  override def isClosed(): F[Boolean] =
    F.delay(closed.get).flatMap(isClosed => if isClosed then F.pure(true) else delegate.isClosed())

  override def isValid(timeout: Int): F[Boolean] = whileOpen(delegate.isValid(timeout))

  override def getMetaData(): F[DatabaseMetaData[F]] = whileOpen(delegate.getMetaData())

  override def setSavepoint(): F[Savepoint] = whileOpen(delegate.setSavepoint())

  override def setSavepoint(name: String): F[Savepoint] = whileOpen(delegate.setSavepoint(name))

  override def releaseSavepoint(savepoint: Savepoint): F[Unit] = whileOpen(delegate.releaseSavepoint(savepoint))

  override def rollback(savepoint: Savepoint): F[Unit] = whileOpen(delegate.rollback(savepoint))

  override def createStatement(resultSetType: Int, resultSetConcurrency: Int): F[Statement[F]] =
    whileOpen {
      track(delegate.createStatement(resultSetType, resultSetConcurrency))
    }

  override def prepareStatement(sql: String, resultSetType: Int, resultSetConcurrency: Int): F[PreparedStatement[F]] =
    whileOpen {
      track(delegate.prepareStatement(sql, resultSetType, resultSetConcurrency))
    }

  override def prepareCall(sql: String, resultSetType: Int, resultSetConcurrency: Int): F[CallableStatement[F]] =
    whileOpen {
      track(delegate.prepareCall(sql, resultSetType, resultSetConcurrency))
    }

  override def prepareStatement(sql: String, autoGeneratedKeys: Int): F[PreparedStatement[F]] =
    whileOpen {
      track(delegate.prepareStatement(sql, autoGeneratedKeys))
    }

  override def setSchema(schema: String): F[Unit] =
    whileOpen {
      remember(originalSchema, delegate.getSchema()) *> delegate.setSchema(schema)
    }

  override def getSchema(): F[String] = whileOpen(delegate.getSchema())

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.pool

import java.util.concurrent.atomic.{ AtomicBoolean, AtomicReference }

import cats.syntax.all.*

import cats.effect.*
import cats.effect.std.Console

import ldbc.sql.*

import ldbc.connector.Connection

/**
 * A high-performance proxy for pooled connections that tracks statements
 * and ensures proper cleanup when connections are returned to the pool.
 * 
 * This implementation uses FastList for statement tracking to minimize
 * allocations and maximize performance, following HikariCP's approach.
 * 
 * @param pooled the pooled connection being wrapped
 * @param releaseCallback callback to invoke when the connection is released
 * @param closeAllStatements whether to close all statements when the connection is released
 * @tparam F the effect type
 */
private[pool] class ProxyConnection[F[_]: Temporal: Console](
  val pooled:         PooledConnection[F],
  releaseCallback:    ProxyConnection[F] => F[Unit],
  closeAllStatements: Boolean = true
) extends Connection[F]:

  private val openStatements = new FastList[Statement[F]]()
  private val delegate: Connection[F] = pooled.connection

  private val closed = new AtomicBoolean(false)

  /**
   * Runs `fa` against the pooled connection, or fails with SQLSTATE `08003` once the proxy is closed, as HikariCP's
   * closed connection does, instead of reaching a connection that may by then belong to the next borrower.
   */
  private def whileOpen[A](fa: => F[A]): F[A] =
    Temporal[F].unit.flatMap { _ =>
      if closed.get then Temporal[F].raiseError(new SQLException("Connection is closed", sqlState = Some("08003")))
      else fa
    }

  private val originalAutoCommit = new AtomicReference[Option[Boolean]](None)
  private val originalReadOnly   = new AtomicReference[Option[Boolean]](None)
  private val originalIsolation  = new AtomicReference[Option[Int]](None)
  private val originalCatalog    = new AtomicReference[Option[String]](None)
  private val originalSchema     = new AtomicReference[Option[String]](None)

  private def remember[A](slot: AtomicReference[Option[A]], current: => F[A]): F[Unit] =
    Temporal[F].unit.flatMap { _ =>
      if slot.get().isDefined then Temporal[F].unit
      else current.map(value => slot.compareAndSet(None, Some(value))).void
    }

  private def restore[A](slot: AtomicReference[Option[A]])(set: A => F[Unit]): F[Unit] =
    Temporal[F].unit.flatMap { _ =>
      slot.getAndSet(None) match
        case Some(value) => set(value)
        case None        => Temporal[F].unit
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
    Temporal[F].unit.map(_ => originalAutoCommit.getAndSet(None)).flatMap {
      case Some(original) =>
        delegate
          .getAutoCommit()
          .flatMap(current => if current == original then Temporal[F].unit else delegate.setAutoCommit(original))
      case None => Temporal[F].unit
    }

  private[pool] def resetState: F[Unit] =
    for
      autoCommit <- delegate.getAutoCommit()
      _          <- if autoCommit then Temporal[F].unit else delegate.rollback()
      _          <- restoreAutoCommit
      _          <- restore(originalReadOnly)(delegate.setReadOnly)
      _          <- restore(originalIsolation)(delegate.setTransactionIsolation)
      _          <- restore(originalSchema)(delegate.setSchema)
      _          <- restore(originalCatalog)(delegate.setCatalog)
    yield ()

  /**
   * Returns the connection to the pool the first time it is called, and does nothing after that, as in MySQL
   * Connector/J and HikariCP.
   *
   * A borrower may close a connection more than once, for example with `close()` and then the resource finalizer.
   * Returning it each time would hand it back while the next borrower is using it, and lend it out once more.
   */
  override def close(): F[Unit] =
    Temporal[F].unit.flatMap { _ =>
      if closed.compareAndSet(false, true) then
        val cleanup = if closeAllStatements then closeTrackedStatements() else Temporal[F].unit
        cleanup >> releaseCallback(this)
      else Temporal[F].unit
    }

  // Track statement creation
  override def createStatement(): F[Statement[F]] = whileOpen {
    delegate.createStatement().map { stmt =>
      openStatements.add(stmt)
      stmt
    }
  }

  override def createStatement(resultSetType: Int, resultSetConcurrency: Int): F[Statement[F]] = whileOpen {
    delegate.createStatement(resultSetType, resultSetConcurrency).map { stmt =>
      openStatements.add(stmt)
      stmt
    }
  }

  override def prepareStatement(sql: String): F[PreparedStatement[F]] = whileOpen {
    delegate.prepareStatement(sql).map { stmt =>
      openStatements.add(stmt)
      stmt
    }
  }

  override def prepareStatement(sql: String, resultSetType: Int, resultSetConcurrency: Int): F[PreparedStatement[F]] =
    whileOpen {
      delegate.prepareStatement(sql, resultSetType, resultSetConcurrency).map { stmt =>
        openStatements.add(stmt)
        stmt
      }
    }

  override def prepareStatement(sql: String, autoGeneratedKeys: Int): F[PreparedStatement[F]] = whileOpen {
    delegate.prepareStatement(sql, autoGeneratedKeys).map { stmt =>
      openStatements.add(stmt)
      stmt
    }
  }

  override def prepareCall(sql: String): F[CallableStatement[F]] = whileOpen {
    delegate.prepareCall(sql).map { stmt =>
      openStatements.add(stmt)
      stmt
    }
  }

  override def prepareCall(sql: String, resultSetType: Int, resultSetConcurrency: Int): F[CallableStatement[F]] =
    whileOpen {
      delegate.prepareCall(sql, resultSetType, resultSetConcurrency).map { stmt =>
        openStatements.add(stmt)
        stmt
      }
    }

  /**
   * Close all tracked statements.
   * This is called when the connection is returned to the pool to ensure
   * no statements leak.
   */
  private def closeTrackedStatements(): F[Unit] = {
    val stmts = List.newBuilder[Statement[F]]
    openStatements.foreach(stmts += _)
    val allStatements = stmts.result()

    // Clear the list first to avoid concurrent modification
    openStatements.clear()

    // Close all statements, logging any errors at debug level
    allStatements.traverse_ { stmt =>
      stmt.close().handleErrorWith { error =>
        // Log at debug level as these errors are typically not critical
        // but may be useful for troubleshooting resource leaks
        Console[F].errorln(
          s"[ProxyConnection] Error closing statement: ${ error.getMessage }. " +
            s"This may indicate a resource leak or connection issue."
        )
      }
    }
  }

  // Delegate all other methods without modification
  override def nativeSQL(sql: String): F[String] = whileOpen {
    delegate.nativeSQL(sql)
  }
  override def getAutoCommit(): F[Boolean] = whileOpen {
    delegate.getAutoCommit()
  }
  override def setAutoCommit(autoCommit: Boolean): F[Unit] = whileOpen {
    remember(originalAutoCommit, delegate.getAutoCommit()) *> delegate.setAutoCommit(autoCommit)
  }
  override def commit(): F[Unit] = whileOpen {
    delegate.commit()
  }
  override def rollback(): F[Unit] = whileOpen {
    delegate.rollback()
  }
  override def getTransactionIsolation(): F[Int] = whileOpen {
    delegate.getTransactionIsolation()
  }
  override def setTransactionIsolation(level: Int): F[Unit] = whileOpen {
    remember(originalIsolation, delegate.getTransactionIsolation()) *> delegate.setTransactionIsolation(level)
  }
  override def isReadOnly: F[Boolean] = whileOpen {
    delegate.isReadOnly
  }
  override def setReadOnly(readOnly: Boolean): F[Unit] = whileOpen {
    remember(originalReadOnly, delegate.isReadOnly) *> delegate.setReadOnly(readOnly)
  }
  override def getCatalog(): F[String] = whileOpen {
    delegate.getCatalog()
  }
  override def setCatalog(catalog: String): F[Unit] = whileOpen {
    remember(originalCatalog, delegate.getCatalog()) *> delegate.setCatalog(catalog)
  }
  override def isClosed(): F[Boolean] =
    Temporal[F].unit.flatMap(_ => if closed.get then Temporal[F].pure(true) else delegate.isClosed())
  override def isValid(timeout: Int): F[Boolean] = whileOpen {
    delegate.isValid(timeout)
  }
  override def getMetaData(): F[DatabaseMetaData[F]] = whileOpen {
    delegate.getMetaData()
  }
  override def setSavepoint(): F[Savepoint] = whileOpen {
    delegate.setSavepoint()
  }
  override def setSavepoint(name: String): F[Savepoint] = whileOpen {
    delegate.setSavepoint(name)
  }
  override def releaseSavepoint(savepoint: Savepoint): F[Unit] = whileOpen {
    delegate.releaseSavepoint(savepoint)
  }
  override def rollback(savepoint: Savepoint): F[Unit] = whileOpen {
    delegate.rollback(savepoint)
  }
  override def setSchema(schema: String): F[Unit] = whileOpen {
    remember(originalSchema, delegate.getSchema()) *> delegate.setSchema(schema)
  }
  override def getSchema(): F[String] = whileOpen {
    delegate.getSchema()
  }

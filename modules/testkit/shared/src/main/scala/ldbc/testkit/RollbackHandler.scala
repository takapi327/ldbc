/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit

import cats.MonadError

import ldbc.sql.{ Connection, DataSource }

import ldbc.effect.{ Async, Resource }
import ldbc.logging.LogHandler
import ldbc.Connector

/**
 * Provides a [[Connector]] backed by a [[TestConnection]] that automatically rolls back
 * all changes when the [[Resource]] is released.
 *
 * Works with any [[DataSource]], so with both `ldbc-mysql` and `ldbc-connector`, and with any
 * effect that has an [[Async]] instance (Cats Effect's `IO` through `ldbc-cats-effect`, ZIO's
 * `Task` through `ldbc-zio`, `Fx` through `ldbc-fx`). Framework-agnostic: can be used with
 * MUnit, Weaver, ScalaTest, zio-test, or any other test framework.
 *
 * DDL statements (CREATE TABLE, DROP TABLE, etc.) cause an implicit COMMIT in MySQL
 * and therefore cannot be rolled back. Do not use this with DDL.
 */
object RollbackHandler:

  /**
   * Acquires a connection with `autocommit=false` whose `commit()` is a no-op. On release, all
   * pending changes are rolled back and the connection is returned to `dataSource`.
   *
   * Use this to build a connector of a bridge yourself, for example
   * `ldbc.future.Connector.fromConnection` for `Future`.
   *
   * @param dataSource the [[DataSource]] to obtain a connection from
   * @return a [[Resource]] that provides the connection, rolled back on release
   */
  def connection[F[_]](dataSource: DataSource[F])(using F: Async[F]): Resource[F, Connection[F]] =
    Resource.make(dataSource.getConnection)(_._2).flatMap {
      case (rawConnection, _) =>
        Resource.make(F.as(rawConnection.setAutoCommit(false), new TestConnection[F](rawConnection): Connection[F]))(
          _ => rawConnection.rollback()
        )
    }

  /**
   * Acquires a [[Connector]] whose underlying connection has `autocommit=false` and
   * intercepts `commit()` as a no-op. On release, all pending changes are rolled back.
   *
   * @param dataSource the [[DataSource]] to obtain a connection from
   * @return a [[Resource]] that provides a [[Connector]] with automatic rollback on release
   */
  def resource[F[_]](dataSource: DataSource[F])(using Async[F], MonadError[F, Throwable]): Resource[F, Connector[F]] =
    resource(dataSource, TestConnector.noopLogHandler[F])

  /**
   * Same as [[resource]], logging the executed statements through `logHandler`.
   *
   * @param dataSource the [[DataSource]] to obtain a connection from
   * @param logHandler the handler that receives the log events of the executed statements
   * @return a [[Resource]] that provides a [[Connector]] with automatic rollback on release
   */
  def resource[F[_]](dataSource: DataSource[F], logHandler: LogHandler[F])(using
    Async[F],
    MonadError[F, Throwable]
  ): Resource[F, Connector[F]] =
    connection(dataSource).map(TestConnector.fromConnection(_, logHandler))

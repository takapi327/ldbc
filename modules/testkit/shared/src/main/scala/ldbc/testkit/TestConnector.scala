/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit

import cats.MonadError

import ldbc.sql.{ Connection, DataSource }

import ldbc.effect.Async
import ldbc.free.KleisliInterpreter
import ldbc.logging.{ LogEvent, LogHandler }
import ldbc.{ Connector, DBIO }

/**
 * Builds a [[Connector]] for any effect `F`, so that the test kit does not depend on one of the
 * effect bridges (`ldbc-cats-effect`, `ldbc-zio`, ...).
 */
private[testkit] object TestConnector:

  /** A [[LogHandler]] that discards every event. */
  def noopLogHandler[F[_]](using F: Async[F]): LogHandler[F] = (_: LogEvent) => F.unit

  /** A [[Connector]] that runs every program on `connection`. */
  def fromConnection[F[_]](connection: Connection[F], logHandler: LogHandler[F])(using
    MonadError[F, Throwable]
  ): Connector[F] =
    new Connector[F]:
      private val interpreter = new KleisliInterpreter[F](logHandler)

      override def run[A](dbio: DBIO[A]): F[A] =
        dbio.foldMap(interpreter.ConnectionInterpreter).run(connection)

  /** A [[Connector]] that obtains a connection from `dataSource` for every program and releases it afterwards. */
  def fromDataSource[F[_]](dataSource: DataSource[F], logHandler: LogHandler[F])(using
    F: Async[F],
    M: MonadError[F, Throwable]
  ): Connector[F] =
    new Connector[F]:
      private val interpreter = new KleisliInterpreter[F](logHandler)

      override def run[A](dbio: DBIO[A]): F[A] =
        F.bracket(dataSource.getConnection)(pair => dbio.foldMap(interpreter.ConnectionInterpreter).run(pair._1))(
          pair => pair._2
        )

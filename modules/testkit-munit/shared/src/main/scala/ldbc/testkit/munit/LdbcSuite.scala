/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit.munit

import scala.concurrent.Future

import cats.MonadError

import cats.effect.IO

import munit.{ CatsEffectSuite, Location }

import ldbc.sql.DataSource

import ldbc.catseffect.concurrentIO
import ldbc.effect.Async
import ldbc.Connector

/**
 * Base trait for ldbc integration tests using MUnit and Cats Effect's `IO`.
 *
 * Extend this trait and implement [[dataSource]] to obtain a database connection. Any
 * [[DataSource]] works, so both `ldbc-mysql` and `ldbc-connector` can be tested.
 * Use [[ephemeralTest]] for tests that should not persist their changes, and
 * [[persistentTest]] for tests that require actual commits (e.g. DDL).
 *
 * For an effect other than `IO`, extend [[LdbcFunSuite]] instead.
 *
 * @example {{{
 * class UserRepositoryTest extends LdbcSuite:
 *
 *   override def dataSource: DataSource[IO] =
 *     MySQLDataSource
 *       .build[IO]("localhost", 3306, "root")
 *       .setPassword("password")
 *       .setDatabase("test_db")
 *       .setSSL(SSL.Trusted)
 *
 *   ephemeralTest("create and findById") { connector =>
 *     val repo = UserRepositoryImpl[IO](connector)
 *     for
 *       created <- repo.create(User(name = "Alice"))
 *       found   <- repo.findById(created.id)
 *     yield assertEquals(found, Some(created))
 *   }
 * }}}
 */
trait LdbcSuite extends CatsEffectSuite, LdbcSuiteLike[IO]:

  override protected def ldbcAsync:      Async[IO]                 = concurrentIO
  override protected def ldbcMonadError: MonadError[IO, Throwable] = IO.asyncForIO

  /**
   * The [[DataSource]] used to obtain database connections for tests.
   * Implement this in your test class to configure the connection.
   */
  override def dataSource: DataSource[IO]

  override def unsafeToFuture[A](fa: IO[A]): Future[A] = fa.unsafeToFuture()(using munitIORuntime)

  override protected def registerTest(name: String)(body: => IO[Unit])(using Location): Unit =
    test(name)(body)

  /**
   * A [[Connector]] backed by [[dataSource]].
   * Each SQL operation acquires its own connection automatically.
   */
  override def connector: Connector[IO] = ldbc.catseffect.Connector.fromDataSource(dataSource)

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit.munit

import cats.MonadError

import munit.Location

import ldbc.effect.Async

/**
 * Base class for ldbc integration tests using MUnit with any effect `F`, for example ZIO's
 * `Task` (instances from `ldbc-zio`) or `Fx` (instances from `ldbc-fx` and `ldbc-future`).
 *
 * Implement [[dataSource]], and [[unsafeToFuture]] to tell MUnit how to run an `F` value. Any
 * [[ldbc.sql.DataSource]] works, so both `ldbc-mysql` and `ldbc-connector` can be tested. For
 * Cats Effect's `IO`, [[LdbcSuite]] needs neither.
 *
 * @example {{{
 * import ldbc.zio.given
 *
 * class UserRepositoryTest extends LdbcFunSuite[Task]:
 *
 *   override def unsafeToFuture[A](fa: Task[A]): Future[A] =
 *     Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.runToFuture(fa))
 *
 *   override def dataSource: DataSource[Task] =
 *     MySQLDataSource
 *       .build[Task]("localhost", 3306, "root")
 *       .setPassword("password")
 *       .setDatabase("test_db")
 *
 *   ephemeralTest("create and findById") { connector =>
 *     val repo = UserRepositoryImpl(connector)
 *     for
 *       created <- repo.create(User(name = "Alice"))
 *       found   <- repo.findById(created.id)
 *     yield assertEquals(found, Some(created))
 *   }
 * }}}
 *
 * @tparam F the effect the tests are written in
 */
abstract class LdbcFunSuite[F[_]](using async: Async[F], monadError: MonadError[F, Throwable])
  extends LdbcSuiteLike[F]:

  override protected def ldbcAsync:      Async[F]                 = async
  override protected def ldbcMonadError: MonadError[F, Throwable] = monadError

  override protected def registerTest(name: String)(body: => F[Unit])(using Location): Unit =
    test(name)(unsafeToFuture(body))

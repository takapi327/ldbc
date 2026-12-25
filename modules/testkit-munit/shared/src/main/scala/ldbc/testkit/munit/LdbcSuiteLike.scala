/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit.munit

import scala.concurrent.Future

import cats.MonadError

import munit.{ FunSuite, Location }

import ldbc.sql.DataSource

import ldbc.effect.Async

import ldbc.testkit.{ RollbackHandler, TestConnector }
import ldbc.Connector

/**
 * The effect-independent part of the ldbc MUnit suites: the test registration
 * ([[ephemeralTest]] / [[persistentTest]]) and the assertions, written against the effect `F`.
 *
 * Extend [[LdbcSuite]] for Cats Effect's `IO`, or [[LdbcFunSuite]] for any other effect.
 */
trait LdbcSuiteLike[F[_]] extends FunSuite:

  /** The [[Async]] instance of `F`, used for the rollback lifecycle. */
  protected def ldbcAsync: Async[F]

  /** The [[MonadError]] instance of `F`, used to interpret the database programs. */
  protected def ldbcMonadError: MonadError[F, Throwable]

  private given Async[F]                 = ldbcAsync
  private given MonadError[F, Throwable] = ldbcMonadError

  /**
   * The [[DataSource]] used to obtain database connections for tests, for example an
   * `ldbc.mysql.MySQLDataSource` or an `ldbc.connector.MySQLDataSource`.
   * Implement this in your test class to configure the connection.
   */
  def dataSource: DataSource[F]

  /**
   * Runs `fa` and completes the returned [[Future]] with its outcome. Used to run `F` values
   * outside a test body, for example in a [[munit.FutureFixture]].
   */
  def unsafeToFuture[A](fa: F[A]): Future[A]

  /** Registers the test `name` whose body is the `F` value `body`. */
  protected def registerTest(name: String)(body: => F[Unit])(using Location): Unit

  /**
   * A [[Connector]] backed by [[dataSource]].
   * Each SQL operation acquires its own connection automatically.
   */
  def connector: Connector[F] = TestConnector.fromDataSource(dataSource, TestConnector.noopLogHandler[F])

  /**
   * Registers a test that runs inside a transaction which is automatically rolled back
   * on completion, regardless of success or failure.
   *
   * Any `commit()` calls inside the test body (including those made by Repository
   * implementations) are intercepted and converted to no-ops, so database state is
   * never persisted.
   *
   * Not suitable for tests that include DDL statements (CREATE TABLE, DROP TABLE, etc.)
   * because MySQL implicitly commits before executing DDL.
   *
   * @param name the test name
   * @param body the test body, receiving a [[Connector]] backed by a rolled-back transaction
   */
  def ephemeralTest(name: String)(body: Connector[F] => F[Unit])(using Location): Unit =
    registerTest(name)(RollbackHandler.resource[F](dataSource).use(body))

  /**
   * Registers a test that runs with a real connection where commits are applied permanently.
   * Use this for DDL tests or when actual persistence is required.
   *
   * @param name the test name
   * @param body the test body, receiving a standard [[Connector]]
   */
  def persistentTest(name: String)(body: Connector[F] => F[Unit])(using Location): Unit =
    registerTest(name)(body(connector))

  /**
   * Asserts that the result of `fa` has exactly `expected` elements.
   *
   * @example {{{
   * assertCount(repo.findAll(), 3)
   * }}}
   */
  def assertCount[A](fa: F[List[A]], expected: Int)(using Location): F[Unit] =
    ldbcAsync.map(fa)(rows => assertEquals(rows.size, expected))

  /**
   * Asserts that the result of `fa` is an empty list.
   *
   * @example {{{
   * assertEmpty(repo.findAll())
   * }}}
   */
  def assertEmpty[A](fa: F[List[A]])(using Location): F[Unit] =
    ldbcAsync.map(fa)(rows => assertEquals(rows.isEmpty, true))

  /**
   * Asserts that the result of `fa` contains the same elements as `expected`,
   * regardless of order. Duplicate elements are taken into account.
   *
   * @example {{{
   * assertRowsUnordered(repo.findAll(), List(user1, user2, user3))
   * }}}
   */
  def assertRowsUnordered[A](fa: F[List[A]], expected: List[A])(using Location): F[Unit] =
    ldbcAsync.map(fa)(rows =>
      assertEquals(
        rows.groupBy(identity).view.mapValues(_.size).toMap,
        expected.groupBy(identity).view.mapValues(_.size).toMap
      )
    )

  /**
   * Asserts that the result of `fa` contains exactly the same elements as `expected`
   * in the same order. Use this when the query result has a meaningful order (e.g. ORDER BY).
   *
   * @example {{{
   * assertRowsOrdered(repo.findAllOrderByName(), List(alice, bob, carol))
   * }}}
   */
  def assertRowsOrdered[A](fa: F[List[A]], expected: List[A])(using Location): F[Unit] =
    ldbcAsync.map(fa)(rows => assertEquals(rows, expected))

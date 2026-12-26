/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit.munit

import scala.concurrent.Future

import cats.MonadError

import munit.FutureFixture

import ldbc.dsl.*

import ldbc.effect.syntax.*
import ldbc.effect.Async
import ldbc.testkit.RollbackHandler

/**
 * The behaviour of [[RollbackHandler]] and of the suites built on [[LdbcSuiteLike]], written once
 * against the effect `F` and run by a subclass per driver and per effect.
 *
 * Each subclass uses its own table, so that the suites can run at the same time.
 */
trait RollbackHandlerTestBase[F[_]] extends LdbcSuiteLike[F]:

  private given Async[F]                 = ldbcAsync
  private given MonadError[F, Throwable] = ldbcMonadError

  protected val host: String = sys.env.getOrElse("MYSQL_HOST", "127.0.0.1")
  protected val port: Int    = sys.env.getOrElse("MYSQL_PORT", "13306").toInt

  /** The table this suite writes to. */
  def table: String

  private def countOf(value: String): F[Option[Int]] =
    sql"SELECT COUNT(*) FROM ${ ident(table) } WHERE value = $value".query[Int].to[Option].readOnly(connector)

  private def insert(value: String): DBIO[Int] =
    sql"INSERT INTO ${ ident(table) } (value) VALUES ($value)".update

  private val tableFixture = new FutureFixture[Unit]("table-setup"):
    override def apply():     Unit         = ()
    override def beforeAll(): Future[Unit] =
      unsafeToFuture(
        sql"CREATE TABLE IF NOT EXISTS ${ ident(table) } (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, value VARCHAR(255) NOT NULL)".update
          .commit(connector)
          .void
      )
    override def afterAll(): Future[Unit] =
      unsafeToFuture(sql"DROP TABLE IF EXISTS ${ ident(table) }".update.commit(connector).void)

  override def munitFixtures = List(tableFixture)

  test("changes are rolled back on resource release") {
    unsafeToFuture(
      for
        _     <- RollbackHandler.resource[F](dataSource).use(connector => insert("ephemeral").commit(connector))
        count <- countOf("ephemeral")
      yield assertEquals(count, Some(0))
    )
  }

  test("rollback occurs even when the resource body raises an error") {
    unsafeToFuture(
      for
        result <- RollbackHandler
                    .resource[F](dataSource)
                    .use { connector =>
                      insert("ephemeral_error").commit(connector) *>
                        ldbcAsync.raiseError[Unit](new RuntimeException("intentional error"))
                    }
                    .attempt
        count <- countOf("ephemeral_error")
      yield
        assert(result.isLeft, "the error raised by the body should be returned")
        assertEquals(count, Some(0))
    )
  }

  test("a transaction committed through the connector is still rolled back on release") {
    unsafeToFuture(
      for
        _ <- RollbackHandler
               .resource[F](dataSource)
               .use(connector => insert("ephemeral_transaction").transaction(connector))
        count <- countOf("ephemeral_transaction")
      yield assertEquals(count, Some(0))
    )
  }

  ephemeralTest("data inserted in ephemeralTest is visible within the test body") { connector =>
    for
      _     <- insert("visible_within").commit(connector)
      count <- sql"SELECT COUNT(*) FROM ${ ident(table) } WHERE value = 'visible_within'"
                 .query[Int]
                 .to[Option]
                 .readOnly(connector)
    yield assertEquals(count, Some(1))
  }

  ephemeralTest("data inserted in ephemeralTest is not visible to other connections") { connector =>
    for
      _     <- insert("invisible_outside").commit(connector)
      count <- countOf("invisible_outside")
    yield assertEquals(count, Some(0))
  }

  persistentTest("data inserted in persistentTest is committed") { connector =>
    for
      _     <- insert("persistent").commit(connector)
      count <- countOf("persistent")
      _     <- sql"DELETE FROM ${ ident(table) } WHERE value = 'persistent'".update.commit(connector)
    yield assertEquals(count, Some(1))
  }

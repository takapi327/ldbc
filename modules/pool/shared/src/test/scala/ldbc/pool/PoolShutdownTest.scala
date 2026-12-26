/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.pool

import scala.concurrent.duration.*

import ldbc.sql.{ Connection, SQLTransientConnectionException }

import ldbc.effect.{ Ref as EffectRef, Resource }
import ldbc.fx.concurrentFx
import ldbc.fx.syntax.*
import ldbc.fx.Fx
import ldbc.fx.FxSuite

/**
 * Tests how the pool ends and how it reports a caller that could not get a connection, as HikariCP does:
 *
 *  - a caller still waiting when the pool closes is told the pool is closed, not that it timed out, since a closed pool
 *    is not worth retrying;
 *  - the acquisition timeout reports how long the caller actually waited, as HikariCP's "request timed out after Nms"
 *    does, rather than only the configured budget;
 *  - closing the pool waits, within `connectionTimeout`, for the connections still being established, as HikariCP's
 *    shutdown waits for its connection-adding executor, so that no socket is left open once the pool is closed.
 */
class PoolShutdownTest extends FxSuite:

  private def config(max: Int, connectionTimeout: FiniteDuration): ConnectionPoolConfig =
    ConnectionPoolConfig(
      minConnections    = 0,
      maxConnections    = max,
      connectionTimeout = connectionTimeout,
      adaptiveSizing    = false
    )

  /** A connection source whose every connection takes `delay` to establish, counting the connections it closes. */
  private def slowCreate(delay: FiniteDuration, released: EffectRef[Fx, Int]): Resource[Fx, Connection[Fx]] =
    Resource.make(Fx.sleep(delay) *> MockConnection().map(c => (c: Connection[Fx])))(connection =>
      released.update(_ + 1) *> connection.close()
    )

  test("a caller waiting when the pool closes is told the pool is closed") {
    for
      released        <- EffectRef.of[Fx, Int](0)
      allocated       <- PooledDataSource.fromConfig(config(1, 5.seconds), slowCreate(3.seconds, released)).allocatedCase
      (pool, release) = allocated
      waiter          <- pool.getConnection.attempt.start
      _               <- Fx.sleep(200.millis)
      start           <- Fx.monotonic
      _               <- pool.close
      result          <- waiter.joinWithNever
      elapsed         <- Fx.monotonic.map(_ - start)
      _               <- release
    yield
      val error = result.left.getOrElse(fail(s"the pool was closed, but the caller got a connection: $result"))
      assert(error.getMessage.contains("Pool is closed"), s"expected the pool to be reported as closed, but got $error")
      assert(
        !error.isInstanceOf[SQLTransientConnectionException],
        s"a closed pool is not worth retrying, so it must not be reported as transient, but got $error"
      )
      assert(elapsed < 4.seconds, s"the caller should be told as soon as the pool closes, but it took $elapsed")
  }

  test("the acquisition timeout reports how long the caller actually waited") {
    for
      released <- EffectRef.of[Fx, Int](0)
      result   <- PooledDataSource
                  .fromConfig(config(1, 300.millis), slowCreate(3.seconds, released))
                  .use(_.getConnection.attempt)
    yield
      val error = result.left.getOrElse(fail(s"the connection takes far longer than the timeout: $result"))
      assert(
        """after \d+ ms""".r.findFirstIn(error.getMessage).isDefined,
        s"the message should give the time the caller waited, but it was: ${ error.getMessage }"
      )
  }

  test("closing the pool waits for a connection still being established and closes it") {
    for
      released        <- EffectRef.of[Fx, Int](0)
      allocated       <- PooledDataSource.fromConfig(config(1, 5.seconds), slowCreate(1.second, released)).allocatedCase
      (pool, release) = allocated
      waiter          <- pool.getConnection.attempt.start
      _               <- Fx.sleep(200.millis)
      _               <- pool.close
      closed          <- released.get
      _               <- waiter.joinWithNever
      _               <- release
    yield assertEquals(closed, 1, "the connection being established when the pool closed should be closed by then")
  }

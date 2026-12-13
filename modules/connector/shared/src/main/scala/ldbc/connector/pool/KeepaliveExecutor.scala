/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.pool

import scala.concurrent.duration.*
import scala.util.Random

import cats.syntax.all.*

import cats.effect.*
import cats.effect.syntax.spawn.*

import fs2.Stream

/**
 * Background task that performs keepalive validation on idle connections.
 * 
 * This executor periodically validates idle connections to prevent them from
 * being closed by firewalls, load balancers, or database idle timeouts.
 * The validation interval includes random variance to avoid synchronized
 * validation across all connections.
 * 
 * @tparam F the effect type
 */
trait KeepaliveExecutor[F[_]]:

  /**
   * Start the keepalive executor background task.
   * 
   * @param pool the connection pool
   * @return a resource that manages the background task
   */
  def start(pool: PooledDataSource[F]): Resource[F, Unit]

object KeepaliveExecutor:

  /**
   * Creates a KeepaliveExecutor for the given configuration.
   * 
   * @param keepaliveTime the base interval for keepalive checks
   * @param metricsTracker the metrics tracker
   * @tparam F the effect type with Async capability
   * @return a new KeepaliveExecutor instance
   */
  def fromAsync[F[_]: Async](
    keepaliveTime:  FiniteDuration,
    metricsTracker: PoolMetricsTracker[F]
  ): KeepaliveExecutor[F] = Impl[F](keepaliveTime, metricsTracker)

  private case class Impl[F[_]: Async](
    keepaliveTime:  FiniteDuration,
    metricsTracker: PoolMetricsTracker[F]
  ) extends KeepaliveExecutor[F]:

    override def start(pool: PooledDataSource[F]): Resource[F, Unit] =
      // Calculate interval with up to 20% variance
      val variance        = (keepaliveTime.toMillis * 0.2).toLong
      val randomizedDelay = keepaliveTime.toMillis + Random.nextLong(variance) - (variance / 2)
      val effectiveDelay  = FiniteDuration(randomizedDelay.max(keepaliveTime.toMillis / 2), MILLISECONDS)

      val task = Stream
        .fixedDelay[F](effectiveDelay)
        .evalMap { _ => performKeepalive(pool) }
        .compile
        .drain

      Resource
        .make(task.start)(_.cancel)
        .void

    private def performKeepalive(pool: PooledDataSource[F]): F[Unit] =
      pool.poolState.get.flatMap { state =>
        if state.closed then Temporal[F].unit
        else
          // Get idle connections that need keepalive
          val idleConnections = state.connections.filter { pooled =>
            state.idleConnections.contains(pooled.id)
          }

          // Validate each idle connection
          idleConnections.traverse_ { pooled =>
            validateIdleConnection(pool, pooled)
          }
      }

    private def validateIdleConnection(
      pool:   PooledDataSource[F],
      pooled: PooledConnection[F]
    ): F[Unit] =
      pool.reserveConnection(pooled).flatMap {
        case true =>
          pooled.state.set(ConnectionState.Reserved) >>
            pool.poolState.update(s => s.copy(idleConnections = s.idleConnections - pooled.id)) >>
            (for
              now   <- Clock[F].realTime.map(_.toMillis)
              valid <- pool.validateConnection(pooled.connection)
              _     <- if valid then {
                     pooled.lastValidatedAt.set(now) >>
                       pooled.state.set(ConnectionState.Idle) >>
                       pool.poolState.update(s => s.copy(idleConnections = s.idleConnections + pooled.id)) >>
                       pool.unreserveConnection(pooled)
                   } else pool.removeConnection(pooled)
            yield ())
        case false =>
          Temporal[F].unit
      }

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.net

import scala.concurrent.duration.*

import cats.syntax.all.*
import cats.Applicative

import cats.effect.*

import ldbc.connector.exception.SQLTimeoutException

/**
 * The time left for the handshake: from reading the server's greeting, through the TLS negotiation, to the end of
 * authentication.
 *
 * As in MySQL Connector/J, which narrows the socket timeout to the remaining login time between `beforeHandshake` and
 * `afterHandshake`, every step of the handshake that waits for the server is bounded by the time left, and a server
 * that accepts the TCP connection but never finishes the handshake fails the attempt instead of holding it forever. The
 * failure releases the socket like any other, so an attempt that a pool has already given up on still ends.
 *
 * Each wait is bounded separately rather than the handshake as a whole, because authentication runs inside the
 * connection's uncancelable exchange, where only a timeout on the read itself can take effect. Writes are bounded too,
 * because the TLS handshake runs on the first write after the upgrade.
 */
private[ldbc] trait LoginDeadline[F[_]]:

  /** Runs `fa`, failing with [[SQLTimeoutException]] if the handshake runs out of time first. */
  def bound[A](fa: F[A]): F[A]

  /** Ends the handshake: from here on, waits are bounded only by the read timeout. */
  def finish: F[Unit]

private[ldbc] object LoginDeadline:

  /** No login timeout: the handshake is bounded only by the read timeout, as with Connector/J's default. */
  def none[F[_]](using F: Applicative[F]): LoginDeadline[F] = new LoginDeadline[F]:
    override def bound[A](fa: F[A]): F[A]    = fa
    override def finish:             F[Unit] = F.unit

  /**
   * Starts the clock for a handshake that may take at most `loginTimeout`.
   *
   * @param loginTimeout how long the handshake may take, or `Duration.Inf` for no limit
   */
  def start[F[_]](loginTimeout: Duration)(using F: Temporal[F]): F[LoginDeadline[F]] =
    loginTimeout match
      case _: Duration.Infinite  => F.pure(none[F])
      case limit: FiniteDuration =>
        F.monotonic.flatMap { now =>
          Ref[F].of[Option[FiniteDuration]](Some(now + limit)).map { deadline =>
            new LoginDeadline[F]:
              override def bound[A](fa: F[A]): F[A] =
                deadline.get.flatMap {
                  case None     => fa
                  case Some(at) =>
                    F.monotonic.flatMap { current =>
                      val remaining = at - current
                      if remaining <= Duration.Zero then F.raiseError(timedOut(limit))
                      else F.timeoutTo(fa, remaining, F.raiseError(timedOut(limit)))
                    }
                }
              override def finish: F[Unit] = deadline.set(None)
          }
        }

  private def timedOut(limit: FiniteDuration): SQLTimeoutException =
    new SQLTimeoutException(
      s"Login timed out after $limit: the server did not complete the handshake.",
      sqlState = Some("08001"),
      hint     = Some("Check that the server is reachable and responding, or raise the login timeout.")
    )

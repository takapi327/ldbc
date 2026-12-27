/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql.net.protocol

import scala.concurrent.duration.FiniteDuration

import ldbc.mysql.data.EnumMySQLSetOption
import ldbc.mysql.net.packet.response.*

/**
 * Utility commands
 *
 * @tparam F
 *   the effect type
 */
trait UtilityCommands[F[_]]:

  /**
   * Quit the connection
   */
  def comQuit(): F[Unit]

  /**
   * Initialize the database
   *
   * @param schema
   *   the name of a schema in which to work
   */
  def comInitDB(schema: String): F[Unit]

  /**
   * Get the statistics of the connection
   */
  def comStatistics(): F[StatisticsPacket]

  /**
   * Check if the server is alive.
   */
  def comPing(): F[Boolean]

  /**
   * Check if the server is alive, waiting at most `readTimeout` for its answer.
   *
   * When the answer does not arrive in time, the ping fails with an [[ldbc.sql.SQLTimeoutException]] and
   * the connection can no longer be used, since its reply is left unread.
   */
  def comPing(readTimeout: FiniteDuration): F[Boolean]

  /**
   * Reset the connection
   */
  def comResetConnection(): F[Unit]

  /**
   * Set an option
   *
   * @param optionOperation
   *   the option operation
   */
  def comSetOption(optionOperation: EnumMySQLSetOption): F[Unit]

  /**
   * Runs `fa` with the execution of several statements per query switched on, and switches it off again afterwards
   * whatever `fa` did.
   *
   * A batch sends its statements joined with `;`, which the server accepts only while `MULTI_STATEMENTS` is on. Leaving
   * it on after a failed batch would let the connection, and whoever borrows it from a pool next, run several statements
   * in one query. MySQL Connector/J switches it off in a `finally` block for the same reason. The original failure is
   * kept when switching off fails as well; a failure to switch off after a successful batch is reported, since the
   * connection is then left in that state. The whole is uncancelable so that cancellation cannot fall between the two.
   */
  def withMultiStatements[A](fa: F[A]): F[A]

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.testkit

import ldbc.sql.Connection

import ldbc.effect.MonadThrow

/**
 * A [[Connection]] wrapper that intercepts `commit()` and `setAutoCommit(true)` to no-ops.
 *
 * Used by [[RollbackHandler]] to prevent actual database commits during tests,
 * ensuring all changes can be rolled back after each test.
 */
private[testkit] class TestConnection[F[_]](underlying: Connection[F])(using F: MonadThrow[F]) extends Connection[F]:

  export underlying.{ commit as _, setAutoCommit as _, * }

  /** Prevents actual commits so the test transaction can be rolled back. */
  override def commit(): F[Unit] = F.unit

  /** Prevents autocommit from being re-enabled, which would make rollback ineffective. */
  override def setAutoCommit(autoCommit: Boolean): F[Unit] = F.unit

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl.exception

class UnexpectedContinuation(
  message: String,
  sql:     Option[String] = None
) extends LdbcException(
    message,
    None,
    None,
    sql
  ):

  override def title: String = "Unexpected Continuation Exception"
  override protected def width = 180

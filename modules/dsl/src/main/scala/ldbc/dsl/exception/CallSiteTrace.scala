/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl.exception

import scala.util.control.NonFatal

import ldbc.dsl.CallSite

/**
 * A marker attached to a failure as a suppressed exception, recording where in user code the DBIO
 * that failed was built or run. Its stack trace is the single call site, so the printed stack trace
 * of the failure links back to user code even though the failure was raised by the interpreter.
 *
 * @param label the name of the method that was called, such as `unsafe` or `readOnly`
 * @param site  where the method was called
 */
final class CallSiteTrace(val label: String, val site: CallSite)
  extends RuntimeException(s"$label was called at ${ site.file }:${ site.line }", null, false, true):

  setStackTrace(Array(site.toStackTraceElement))

  /** The stack trace is the call site alone, so the expensive capture of the current stack is skipped. */
  override def fillInStackTrace(): Throwable = this

object CallSiteTrace:

  /**
   * Records the call site on a non-fatal failure, unless the same method at the same call site is
   * already recorded on it.
   */
  private[ldbc] def attach(error: Throwable, label: String, site: CallSite): Unit =
    val recorded = error.getSuppressed.exists {
      case trace: CallSiteTrace => trace.label == label && trace.site == site
      case _                    => false
    }
    if NonFatal(error) && !recorded then error.addSuppressed(new CallSiteTrace(label, site))

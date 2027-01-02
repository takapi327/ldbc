/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

import ldbc.dsl.Parameter

/**
 * An assignment of a value or an expression to a column in an UPDATE, built with `Column#:=`.
 *
 * @param statement  the `column = ...` part of the SET clause
 * @param parameters the values bound by the assignment, in the order they appear
 */
final case class Assignment(statement: String, parameters: List[Parameter.Dynamic])

/**
 * Collects the assignments that an `update` function returns: a single assignment, or a tuple of
 * them, which are set in order.
 *
 * @tparam P the type of what the function returns
 */
trait Assignments[P]:

  /** The assignments in `p`, in order. */
  def assignments(p: P): List[Assignment]

object Assignments:

  given single: Assignments[Assignment] = List(_)

  given empty: Assignments[EmptyTuple] = _ => Nil

  given cons[H, T <: Tuple](using h: Assignments[H], t: Assignments[T]): Assignments[H *: T] =
    p => h.assignments(p.head) ++ t.assignments(p.tail)

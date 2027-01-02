/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

import scala.annotation.targetName

import cats.data.NonEmptyList

import ldbc.dsl.{ Parameter, SQL }

/**
 * A `REPLACE` statement, which inserts rows and first deletes the existing rows that the new rows would duplicate on a
 * unique or primary key.
 *
 * {{{
 *   TableQuery[City].replace((1L, "Tokyo"))
 *   // REPLACE INTO city (`id`, `name`) VALUES (?,?)
 * }}}
 *
 * @tparam A
 *   The type of Table.
 */
case class Replace[A](table: A, statement: String, params: List[Parameter.Dynamic]) extends Command:

  @targetName("combine")
  override def ++(sql: SQL): SQL = this.copy(statement = statement ++ sql.statement, params = params ++ sql.params)

object Replace:

  /** A `REPLACE` statement of the given columns, waiting for its values. */
  case class Into[A, B](table: A, statement: String, columns: Column[B]):

    /**
     * Replaces the rows `head` and `tail`.
     *
     * {{{
     *   TableQuery[City]
     *     .replaceInto(city => (city.id, city.name))
     *     .values((1L, "Tokyo"))
     * }}}
     */
    def values(head: B, tail: B*): Replace[A] = values(NonEmptyList(head, tail.toList))

    /** Replaces the rows `values`. */
    def values(values: NonEmptyList[B]): Replace[A] =
      Replace(
        table,
        s"$statement ${ Insert.valuesClause(columns, values.length) }",
        Insert.encodeAll(columns, values)
      )

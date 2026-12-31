/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

/**
 * The optional side of a join, such as the right table of a LEFT JOIN, whose row may be missing.
 *
 * Its columns are accessed by the names of the fields of the model through `Selectable` fields, each
 * made optional; a field that is already optional stays a single `Option`. A name the model does not
 * have is a compile error. The query builders, the schema tables and subqueries all use it for their
 * optional side.
 *
 * @param $name      the name of the table in the statement
 * @param columns    the columns of the table, in the order of the fields of the model
 * @param fieldNames the names of the fields of the model, in the same order as `columns`
 * @param *          the whole row, `None` when the row is missing
 * @tparam T the model
 */
final case class OptionalTable[T] private[ldbc] (
  @annotation.nowarn("id=E230") $name: String,
  columns:                             List[Column[?]],
  fieldNames:                          List[String],
  *                                  : Column[Option[T]]
) extends AbstractTable.Opt[T],
          Selectable:

  override def statement: String = $name

  /** Each field of the model, as its column made optional. */
  type Fields = NamedTuple.Map[NamedTuple.From[T], OptionalTable.Column]

  /** The column of the field `name`, which the type checker has already checked against [[Fields]], made optional. */
  def selectDynamic(name: String): Column[?] = Column.optional(columns(fieldNames.indexOf(name)))

object OptionalTable:

  /** A type function that drops one `Option` from an optional type, so that a column is optional only once. */
  type Flatten[T] = T match
    case Option[t] => t
    case _         => T

  /** The column of a field of type `A` on the optional side of a join. */
  type Column[A] = ldbc.statement.Column[Option[Flatten[A]]]

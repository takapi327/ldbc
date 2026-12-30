/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

import scala.NamedTuple.withNames
import scala.compiletime.constValueTuple

import ldbc.dsl.Parameter
import ldbc.dsl.codec.{ Decoder, Encoder }

/**
 * Describes what a `select` projection returns.
 *
 * A projection is what the function passed to `select` builds from the columns of the table: a
 * single column, a whole table, a tuple of those, or a named tuple of those. The result type of the
 * query follows the shape of the projection, so `select(c => (id = c.id, name = c.name))` returns
 * `(id: Long, name: String)`.
 *
 * @tparam P the type of the projection
 */
trait Projection[P]:

  /** The type of a row of the result. */
  type Out

  /** The projection as a single column that reads a whole row. */
  def column(p: P): Column[Out]

  /** The columns of the projection, one per element, in the order they are selected. */
  def elements(p: P): List[Column[?]]

object Projection:

  type Aux[P, O] = Projection[P] { type Out = O }

  /** A single column, or anything that is one, such as a function or an aggregate, returns its value. */
  given column[A, C <: Column[A]]: Aux[C, A] = new Projection[C]:
    type Out = A
    override def column(p: C):   Column[A]       = p
    override def elements(p: C): List[Column[?]] = List(p)

  /** A whole table returns its model. The optional side of a join returns an optional model. */
  given table[T, X <: AbstractTable[T]]: Aux[X, T] = new Projection[X]:
    type Out = T
    override def column(p: X):   Column[T]       = p.*
    override def elements(p: X): List[Column[?]] = List(p.*)

  /** A tuple of one projection returns a tuple of one value. */
  given single[H](using h: Projection[H]): Aux[H *: EmptyTuple, h.Out *: EmptyTuple] =
    new Projection[H *: EmptyTuple]:
      type Out = h.Out *: EmptyTuple
      override def column(p: H *: EmptyTuple): Column[h.Out *: EmptyTuple] =
        h.column(p.head).imap(_ *: EmptyTuple)(_.head)
      override def elements(p: H *: EmptyTuple): List[Column[?]] = List(h.column(p.head))

  /** A tuple of projections returns a tuple of their values. */
  given cons[H, T <: NonEmptyTuple](using
    h: Projection[H],
    t: Projection[T] { type Out <: Tuple }
  ): Aux[H *: T, h.Out *: t.Out] =
    new Projection[H *: T]:
      type Out = h.Out *: t.Out
      override def column(p: H *: T): Column[h.Out *: t.Out] =
        h.column(p.head).product(t.column(p.tail)).imap((head, tail) => head *: tail)(row => (row.head, row.tail))
      override def elements(p: H *: T): List[Column[?]] = h.column(p.head) :: t.elements(p.tail)

  /**
   * A named tuple of projections returns a named tuple of their values. Each element that is a
   * single column is selected with its name as the column alias, which makes the statement readable
   * and lets a subquery refer to the column by that name. An element that spans several columns,
   * such as a whole table, cannot have one alias and is selected as it is.
   */
  inline given named[N <: Tuple, V <: Tuple](using
    v: Projection[V] { type Out <: Tuple }
  ): Aux[NamedTuple.NamedTuple[N, V], NamedTuple.NamedTuple[N, v.Out]] =
    Named[N, V, v.Out](constValueTuple[N].toList.map(_.toString), v)

  private[ldbc] final class Named[N <: Tuple, V <: Tuple, O <: Tuple](
    names: List[String],
    v:     Projection[V] { type Out = O }
  ) extends Projection[NamedTuple.NamedTuple[N, V]]:
    type Out = NamedTuple.NamedTuple[N, O]

    override def elements(p: NamedTuple.NamedTuple[N, V]): List[Column[?]] = v.elements(p.toTuple)

    override def column(p: NamedTuple.NamedTuple[N, V]): Column[NamedTuple.NamedTuple[N, O]] =
      val row        = v.column(p.toTuple)
      val selectList = elements(p)
        .zip(names)
        .map { (column, name) =>
          val expression = column.alias.getOrElse(column.name)
          if column.values == 1 then s"$expression AS `$name`" else expression
        }
        .mkString(", ")
      new Column[NamedTuple.NamedTuple[N, O]]:
        override def name:                        String                                  = selectList
        override def alias:                       Option[String]                          = None
        override def parameters:                  List[Parameter.Dynamic]                 = row.parameters
        override def as(name: String):            Column[NamedTuple.NamedTuple[N, O]]     = this
        override def decoder:                     Decoder[NamedTuple.NamedTuple[N, O]]    = row.decoder.map(_.withNames[N])
        override def encoder:                     Encoder[NamedTuple.NamedTuple[N, O]]    = row.encoder.contramap(_.toTuple)
        override def values:                      Int                                     = row.values
        override def updateStatement:             String                                  = row.updateStatement
        override def duplicateKeyUpdateStatement: String                                  = row.duplicateKeyUpdateStatement
        override private[ldbc] def list:          List[Column[?]]                         = row.list

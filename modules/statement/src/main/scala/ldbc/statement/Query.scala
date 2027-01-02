/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

import scala.compiletime.constValueTuple
import scala.deriving.Mirror

import ldbc.dsl.{ Query as DslQuery, SQL }
import ldbc.dsl.codec.Decoder

/**
 * Trait represents a read-only query in MySQL.
 *
 * @tparam A
 *   The type of Table. in the case of Join, it is a Tuple of type Table.
 * @tparam B
 *   Scala types to be converted by Decoder
 */
trait Query[A, B] extends SQL:

  /** Trait for generating SQL table information. */
  def table: A

  /** Union-type column list */
  def columns: Column[B]

  /** The dialect the query is rendered in, taken from the table the query was built from. */
  private[ldbc] def dialect: Dialect

  /**
   * A method to convert a query to a [[ldbc.dsl.Query]].
   *
   * {{{
   *   TableQuery[User].select(v => v.name *: v.age).query
   * }}}
   *
   * @return
   * A [[ldbc.dsl.Query]] instance
   */
  def query: DslQuery[B] = DslQuery.Impl[B](statement, params, columns.decoder)

  /**
   * Uses this query as a table, `FROM (SELECT ...) AS alias`, whose columns are the names of the
   * named tuple it selects. Each element of the named tuple must be a single column.
   *
   * {{{
   *   val stats = city
   *     .select(c => (code = c.countryCode, cities = c.id.count))
   *     .groupBy(_.countryCode)
   *     .asTable("stats")
   *
   *   country.join(stats).on((co, s) => co.code === s.code).select((co, s) => (name = co.name, cities = s.cities))
   * }}}
   *
   * @param alias the name of the table in the statement
   */
  inline def asTable[N <: Tuple, V <: Tuple](alias: String)(using
    B =:= NamedTuple.NamedTuple[N, V]
  ): TableQuery[SubqueryTable[N, V], OptionalTable[NamedTuple.NamedTuple[N, V]]] =
    SubqueryTable[N, V](alias, statement, params, constValueTuple[N].toList.map(_.toString), columns.list, dialect)

  /**
   * A method to convert a query to a [[ldbc.dsl.Query]].
   *
   * {{{
   *   TableQuery[User].selectAll.queryTo[User]
   * }}}
   *
   * @return
   * A [[ldbc.dsl.Query]] instance
   */
  def queryTo[P <: Product](using
    m1:      Mirror.ProductOf[P],
    m2:      Mirror.ProductOf[B],
    check:   m1.MirroredElemTypes =:= m2.MirroredElemTypes,
    decoder: Decoder[P]
  ): DslQuery[P] =
    DslQuery.Impl[P](statement, params, decoder)

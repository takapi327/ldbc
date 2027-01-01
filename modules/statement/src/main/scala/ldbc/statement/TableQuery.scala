/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

import scala.annotation.targetName
import scala.compiletime.*
import scala.deriving.Mirror

import cats.data.NonEmptyList

import ldbc.dsl.Parameter

import ldbc.statement.internal.QueryConcat

/**
 * Trait for constructing SQL Statement from Table information.
 *
 * @tparam A
 *   The type of Table. in the case of Join, it is a Tuple of type Table.
 * @tparam O
 *   The type of Optional Table. in the case of Join, it is a Tuple of type Optional Table.
 */
trait TableQuery[A, O]:

  type Entity = TableQuery.Extract[A]

  private[ldbc] def table: A

  private[ldbc] def column: Column[Entity]

  private[ldbc] def params: List[Parameter.Dynamic]

  /** The dialect every query built from this table is rendered in. */
  private[ldbc] def dialect: Dialect

  /** Name of Table */
  def name: String

  /**
   * Method to construct a query to select a table.
   *
   * {{{
   *   TableQuery[City]
   *     .select(city => city.id *: city.name)
   * }}}
   *
   * The result type follows the shape of what `func` returns: a column, a whole table, a tuple of
   * those, or a named tuple of those, whose names become the column aliases.
   *
   * {{{
   *   TableQuery[City]
   *     .select(city => (id = city.id, name = city.name))   // Select[?, (id: Long, name: String)]
   * }}}
   *
   * @param func
   *   Function to construct an expression using the columns that Table has.
   * @tparam P
   *   The type of the projection
   * @tparam O
   *   The type of a row of the result, inferred from the projection so that it is shown as a concrete type
   */
  def select[P, O](func: A => P)(using projection: Projection.Aux[P, O]): Select[A, O] =
    val columns = projection.column(func(table))
    Select(
      table,
      columns,
      s"SELECT ${ columns.alias.getOrElse(columns.name) } FROM $name",
      columns.parameters ++ params,
      dialect
    )

  /**
   * Method to construct a query to select all columns of a table.
   *
   * {{{
   *   TableQuery[City]
   *     .selectAll
   * }}}
   */
  def selectAll: Select[A, Entity] =
    Select(
      table,
      column,
      s"SELECT ${ column.alias.getOrElse(column.name) } FROM $name",
      column.parameters ++ params,
      dialect
    )

  /**
   * Method to construct a query to insert a table.
   *
   * {{{
   *   TableQuery[City]
   *     .insertInto(city => city.id *: city.name)
   *     .values((1L, "Tokyo"))
   * }}}
   * 
   * If you want to use a join, consider using select as follows
   * 
   * {{{
   *    TableQuery[City]
   *      .insertInto(city => city.id *: city.name)
   *      .select(
   *        TableQuery[Country]
   *          .join(TableQuery[City])
   *          .on((country, city) => country.id === city.countryId)
   *          .select((country, city) => country.id *: city.name)
   *          .where((country, city) => city.population > 1000000)
   *      )
   * }}}
   *
   * A named tuple of columns takes its values as a named tuple, so the values are matched to the
   * columns by name: `insertInto(c => (name = c.name, population = c.population)).values((name = "Tokyo", population = 1))`.
   *
   * @param func
   *   Function to construct an expression using the columns that Table has.
   * @tparam P
   *   The type of the projection of the columns to insert
   * @tparam C
   *   Scala types to be converted by Encoder
   */
  inline def insertInto[P, C](func: A => P)(using projection: Projection.Aux[P, C]): Insert.Into[A, C] =
    inline this match
      case Join.On(_, _, _, _, _) => error("Join Query does not yet support Insert processing.")
      case _                      => Insert.Into(table, s"INSERT INTO $name", projection.column(func(table)), dialect)

  /**
   * Method to construct a query to insert a table.
   *
   * {{{
   *   TableQuery[City]
   *     .insert((1L, "Tokyo"))
   * }}}
   *
   * @param mirror
   *   Mirror of Entity
   * @param head
   *   Value to be inserted into the table
   * @param tail
   *   Value to be inserted into the table
   */
  inline def insert(using
    mirror: Mirror.ProductOf[Entity]
  )(
    head: mirror.MirroredElemTypes,
    tail: mirror.MirroredElemTypes*
  ): Insert[A] =
    inline this match
      case Join.On(_, _, _, _, _) => error("Join Query does not yet support Insert processing.")
      case _ => insertEntities(NonEmptyList(head, tail.toList).map(tuple => mirror.fromProduct(tuple)))

  /**
   * Method to construct a query to insert a table.
   *
   * Values are always encoded through the entity mapping defined by the table's `*` projection,
   * so the parameter order matches the column order even when it differs from the field order.
   *
   * @param values
   *   Value to be inserted into the table
   */
  private def insertEntities(values: NonEmptyList[Entity]): Insert[A] =
    Insert.Impl(
      table     = table,
      statement = s"INSERT INTO $name ${ Insert.valuesClause(column, values.length) }",
      params    = params ++ Insert.encodeAll(column, values),
      dialect   = dialect
    )

  /**
   * Constructs a `REPLACE` statement of the rows `head` and `tail`, which takes the values as [[insert]] does. A row
   * that would duplicate a unique or primary key replaces the existing row.
   *
   * {{{
   *   TableQuery[City].replace((1L, "Tokyo"), (2L, "Osaka"))
   *   // REPLACE INTO city (`id`, `name`) VALUES (?,?),(?,?)
   * }}}
   */
  inline def replace(using
    mirror: Mirror.ProductOf[Entity]
  )(
    head: mirror.MirroredElemTypes,
    tail: mirror.MirroredElemTypes*
  ): Replace[A] =
    inline this match
      case Join.On(_, _, _, _, _) => error("Join Query does not yet support Replace processing.")
      case _                      =>
        val values = NonEmptyList(head, tail.toList).map(tuple => mirror.fromProduct(tuple))
        Replace(
          table,
          s"REPLACE INTO $name ${ Insert.valuesClause(column, values.length) }",
          params ++ Insert.encodeAll(column, values)
        )

  /**
   * Constructs a `REPLACE` statement of the columns selected by `func`, which takes the values as [[insertInto]] does.
   *
   * {{{
   *   TableQuery[City]
   *     .replaceInto(city => (city.id, city.name))
   *     .values((1L, "Tokyo"))
   *   // REPLACE INTO city (`id`, `name`) VALUES (?,?)
   * }}}
   */
  inline def replaceInto[P, C](func: A => P)(using projection: Projection.Aux[P, C]): Replace.Into[A, C] =
    inline this match
      case Join.On(_, _, _, _, _) => error("Join Query does not yet support Replace processing.")
      case _                      => Replace.Into(table, s"REPLACE INTO $name", projection.column(func(table)))

  /**
   * Method to construct a query to insert a table.
   *
   * {{{
   *   TableQuery[City] += City(1L, "Tokyo")
   * }}}
   *
   * @param value
   *   Value to be inserted into the table
   */
  @targetName("insertProduct")
  inline def +=(value: Entity): Insert[A] =
    inline this match
      case Join.On(_, _, _, _, _) => error("Join Query does not yet support Insert processing.")
      case _                      =>
        Insert.Impl(
          table     = table,
          statement = s"INSERT INTO $name ${ column.insertStatement }",
          params    = params ++ Parameter.Dynamic.many(column.encoder.encode(value)),
          dialect   = dialect
        )

  /**
   * Method to construct a query to insert a table.
   *
   * {{{
   *   TableQuery[City] ++= List(City(1L, "Tokyo"), City(2L, "Osaka"))
   * }}}
   *
   * @param head
   *   Value to be inserted into the table
   * @param tail
   *   Value to be inserted into the table
   */
  @targetName("insertProducts")
  inline def ++=(head: Entity, tail: Entity*): Insert[A] = ++=(NonEmptyList(head, tail.toList))

  /**
   * Method to construct a query to insert a table.
   *
   * {{{
   *   TableQuery[City] ++= NonEmptyList(City(1L, "Tokyo"), City(2L, "Osaka"))
   * }}}
   *
   * @param values
   *   Value to be inserted into the table
   */
  @targetName("insertProducts")
  inline def ++=(values: NonEmptyList[Entity]): Insert[A] =
    inline this match
      case Join.On(_, _, _, _, _) => error("Join Query does not yet support Insert processing.")
      case _                      => insertEntities(values)

  /**
   * Method to construct a query to update a table.
   *
   * {{{
   *   TableQuery[City]
   *     .update(city => city.id *: city.name)((1L, "Tokyo"))
   * }}}
   *
   * @param func
   *   Function to construct an expression using the columns that Table has.
   * @param values
   *   Value to be updated in the table
   * @tparam C
   *   Scala types to be converted by Encoder
   */
  inline def update[P, C](func: A => P)(using projection: Projection.Aux[P, C])(values: C): Update[A] =
    inline this match
      case Join.On(_, _, _, _, _) => error("Join Query does not yet support Update processing.")
      case _                      =>
        val columns          = projection.column(func(table))
        val parameterBinders = Parameter.Dynamic.many(columns.encoder.encode(values))
        Update.Impl[A](table, s"UPDATE $name SET ${ columns.updateStatement }", params ++ parameterBinders)

  /**
   * Method to construct a query to update a table with assignments, which may set a column to an
   * expression of its own value.
   *
   * {{{
   *   TableQuery[City]
   *     .update(city => (city.population := city.population + 1, city.district := "Tokyo-to"))
   * }}}
   *
   * @param func
   *   Function that returns an assignment, or a tuple of assignments, built with `Column#:=`.
   * @tparam P
   *   The type of the assignments
   */
  inline def update[P](func: A => P)(using assignments: Assignments[P]): Update[A] =
    inline this match
      case Join.On(_, _, _, _, _) => error("Join Query does not yet support Update processing.")
      case _                      =>
        val list = assignments.assignments(func(table))
        Update.Impl[A](
          table,
          s"UPDATE $name SET ${ list.map(_.statement).mkString(", ") }",
          params ++ list.flatMap(_.parameters)
        )

  /**
   * Method to construct a query to update a table.
   *
   * {{{
   *   TableQuery[City]
   *     .update(City(1L, "Tokyo"))
   * }}}
   *
   * @param value
   *   Value to be updated in the table
   */
  def update(value: Entity): Update[A] =
    val parameterBinders = Parameter.Dynamic.many(column.encoder.encode(value))
    val statement        =
      s"UPDATE $name SET ${ column.updateStatement }"
    Update.Impl[A](table, statement, params ++ parameterBinders)

  /**
   * Method to construct a query to delete a table.
   *
   * {{{
   *   TableQuery[City]
   *     .delete
   * }}}
   */
  def delete: Delete[A] = Delete[A](table, s"DELETE FROM $name", params)

  /**
   * Function to return a Schema object for executing DDL.
   * 
   * {{{
   *   TableQuery[City].schema
   * }}}
   */
  def schema: Schema = Schema.empty

  /**
   * Method to construct a query to join a table.
   *
   * {{{
   *   TableQuery[City]
   *     .join(TableQuery[Country])
   *     .on((city, country) => city.countryId === country.id)
   * }}}
   */
  infix def join[B, BO, AB, OO](
    other: TableQuery[B, BO]
  )(using QueryConcat.Aux[A, B, AB], QueryConcat.Aux[O, BO, OO]): Join[A, B, AB, OO] =
    Join(this, other)

  /**
   * Method to construct a query to left join a table.
   *
   * {{{
   *   TableQuery[City]
   *     .leftJoin(TableQuery[Country])
   *     .on((city, country) => city.countryId === country.id)
   * }}}
   */
  infix def leftJoin[B, BO, OB, OO](
    other: TableQuery[B, BO]
  )(using QueryConcat.Aux[A, BO, OB], QueryConcat.Aux[O, BO, OO]): Join[A, B, OB, OO] =
    Join.lef(this, other.toOption)

  /**
   * Method to construct a query to right join a table.
   *
   * {{{
   *   TableQuery[City]
   *     .rightJoin(TableQuery[Country])
   *     .on((city, country) => city.countryId === country.id)
   * }}}
   */
  infix def rightJoin[B, BO, OB, OO](other: TableQuery[B, BO])(using
    QueryConcat.Aux[O, B, OB],
    QueryConcat.Aux[O, BO, OO]
  ): Join[A, B, OB, OO] =
    Join.right(this.toOption, other)

  private[ldbc] def toOption: TableQuery[A, O]

  private[ldbc] def asVector(): Vector[TableQuery[?, ?]] =
    this match
      case Join.On(left, right, _, _, _) => left.asVector() ++ right.asVector()
      case r: TableQuery[?, ?]           => Vector(r)

object TableQuery:

  type Extract[T] = T match
    case AbstractTable[t]       => t
    case AbstractTable[t] *: tn => t *: Extract[tn]

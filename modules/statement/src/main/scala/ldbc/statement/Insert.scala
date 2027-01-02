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
 * Trait for building Statements to be added.
 *
 * @tparam A
 *  The type of Table. in the case of Join, it is a Tuple of type Table.
 */
sealed trait Insert[A] extends Command:

  /** A model for generating queries from Table information. */
  def table: A

  /** The dialect the statement is rendered in. */
  private[ldbc] def dialect: Dialect

  /** Whether the rows are given by VALUES, which MySQL can name with a row alias. */
  private[ldbc] def hasValuesRows: Boolean

  /**
   * Inserts with `INSERT IGNORE`, which skips the rows that would duplicate a unique or primary key instead of failing.
   *
   * {{{
   *   TableQuery[City].insert((1L, "Tokyo")).ignore
   *   // INSERT IGNORE INTO city (`id`, `name`) VALUES (?,?)
   * }}}
   */
  def ignore: Insert[A]

  /**
   * Updates the given columns of an existing row, when the insert would duplicate a unique or primary key, with the
   * values of the row that was going to be inserted.
   *
   * {{{
   *   TableQuery[City]
   *     .insert((1L, "Tokyo"))
   *     .onDuplicateKeyUpdate(_.name)
   *   // MySQL:   ... VALUES (?,?) AS incoming ON DUPLICATE KEY UPDATE `name` = incoming.`name`
   *   // MariaDB: ... VALUES (?,?) ON DUPLICATE KEY UPDATE `name` = VALUES(`name`)
   * }}}
   */
  def onDuplicateKeyUpdate[B](func: A => Column[B]): Insert.DuplicateKeyUpdate[A] =
    onDuplicateKeyUpdate[List[Assignment]] { (table, incoming) =>
      func(table).list.map { column =>
        val any = column.asInstanceOf[Column[Any]]
        any := incoming(any)
      }
    }(using (assignments: List[Assignment]) => assignments)

  /**
   * Updates an existing row, when the insert would duplicate a unique or primary key, with assignments that can refer
   * to the existing row, to the row that was going to be inserted, and to values.
   *
   * {{{
   *   TableQuery[City]
   *     .insert((1L, "Tokyo", 100))
   *     .onDuplicateKeyUpdate((city, incoming) =>
   *       (city.population := city.population ++ incoming(city.population), city.name := incoming(city.name))
   *     )
   *   // MySQL:   ... AS incoming ON DUPLICATE KEY UPDATE `population` = city.`population` + incoming.`population`, `name` = incoming.`name`
   *   // MariaDB: ... ON DUPLICATE KEY UPDATE `population` = city.`population` + VALUES(`population`), `name` = VALUES(`name`)
   * }}}
   *
   * @param func
   *   A function of the table, whose columns are those of the existing row, and of [[Insert.Incoming]], which refers
   *   to the columns of the row that was going to be inserted.
   */
  def onDuplicateKeyUpdate[P](func: (A, Insert.Incoming) => P)(using
    assignments: Assignments[P]
  ): Insert.DuplicateKeyUpdate[A] =
    val incoming  = Insert.Incoming(dialect == Dialect.MySQL && hasValuesRows)
    val assigned  = assignments.assignments(func(table, incoming))
    val rowAlias  = if incoming.usesRowAlias then s" AS ${ Insert.Incoming.RowAlias }" else ""
    val statement =
      s"${ this.statement }$rowAlias ON DUPLICATE KEY UPDATE ${ assigned.map(_.statement).mkString(", ") }"
    Insert.DuplicateKeyUpdate(table, statement, params ++ assigned.flatMap(_.parameters))

  /**
   * Methods for constructing INSERT ... ON DUPLICATE KEY UPDATE statements.
   *
   * {{{
   *   TableQuery[City]
   *     .insert((1L, "Tokyo"))
   *     .onDuplicateKeyUpdate(_.name, "Osaka")
   * }}}
   */
  @deprecated(
    "Use onDuplicateKeyUpdate((table, _) => table.column := value), which can also refer to the row that was going to be inserted",
    "0.10.0"
  )
  def onDuplicateKeyUpdate[B](func: A => Column[B], value: B): Insert.DuplicateKeyUpdate[A] =
    val columns = func(table)
    Insert.DuplicateKeyUpdate(
      table,
      s"$statement ON DUPLICATE KEY UPDATE ${ columns.name } = ?",
      params ++ Parameter.Dynamic.many(columns.encoder.encode(value))
    )

object Insert:

  /**
   * Refers to the columns of the row that was going to be inserted, in the assignments of
   * [[Insert.onDuplicateKeyUpdate]].
   *
   * MySQL 8.0.19 and later name the row with a row alias, as `incoming.column`. MariaDB, and `INSERT ... SELECT` in
   * MySQL, which cannot have a row alias, use `VALUES(column)`.
   */
  final class Incoming private[statement] (private[statement] val usesRowAlias: Boolean):

    /** The column `column` of the row that was going to be inserted. */
    def apply[T](column: Column[T]): Column[T] =
      if column.list.length != 1 then
        throw new IllegalArgumentException(
          s"incoming refers to one column at a time, but (${ column.name }) has ${ column.list.length } columns."
        )
      val rendered = if usesRowAlias then s"${ Incoming.RowAlias }.${ column.name }" else s"VALUES(${ column.name })"
      Column.Impl[T](rendered, Some(rendered), column.decoder, column.encoder)

  object Incoming:

    /** The row alias that names the row that was going to be inserted, in MySQL. */
    private[statement] val RowAlias: String = "incoming"

  case class Impl[A](table: A, statement: String, params: List[Parameter.Dynamic], dialect: Dialect) extends Insert[A]:

    @targetName("combine")
    override def ++(sql: SQL): SQL = this.copy(statement = statement ++ sql.statement, params = params ++ sql.params)

    override private[ldbc] def hasValuesRows: Boolean = true

    override def ignore: Insert[A] = this.copy(statement = withIgnore(statement))

  case class Into[A, B](table: A, statement: String, columns: Column[B], dialect: Dialect):

    /**
     * Method for constructing INSERT ... VALUES statements.
     *
     * {{{
     *   TableQuery[City]
     *     .insertInto(city => city.id *: city.name)
     *     .values((1L, "Tokyo"))
     * }}}
     *
     * @param head
     *   The values to be inserted.
     * @param tail
     *   The values to be inserted.
     */
    def values(head: B, tail: B*): Values[A] = values(NonEmptyList(head, tail.toList))

    /**
     * Method for constructing INSERT ... VALUES statements.
     *
     * {{{
     *   TableQuery[City]
     *     .insertInto(city => city.id *: city.name)
     *     .values(NonEmptyList.one(1L, "Tokyo"))
     * }}}
     *
     * @param values
     *   The values to be inserted.
     */
    def values(values: NonEmptyList[B]): Values[A] =
      Values(table, s"$statement ${ valuesClause(columns, values.length) }", encodeAll(columns, values), dialect, true)

    /**
     * Method for constructing INSERT ... SELECT statements.
     *
     * {{{
     *   TableQuery[City]
     *     .insertInto(city => city.id *: city.name)
     *     .select(
     *       TableQuery[Country]
     *         .select(country => country.id *: country.name)
     *     )
     * }}}
     *
     * @param select
     *   The SELECT statement to be inserted.
     * @tparam C
     *   The type of the column to be inserted.
     */
    def select[C](select: Select[C, B]): Values[A] =
      Values(table, s"$statement (${ columns.name }) ${ select.statement }", select.params, dialect, false)

    /**
     * Method for constructing INSERT ... SELECT statements.
     *
     * {{{
     *   TableQuery[City]
     *     .insertInto(city => city.id *: city.name)
     *     .select(
     *       TableQuery[Country]
     *         .select(country => country.id *: country.name)
     *         .where(_.name === "Japan")
     *     )
     * }}}
     *
     * @param where
     *   The WHERE statement to be inserted.
     * @tparam C
     *   The type of the column to be inserted.
     */
    def select[C](where: Where.Q[C, B]): Values[A] =
      Values(table, s"$statement (${ columns.name }) ${ where.statement }", where.params, dialect, false)

  case class Values[A](
    table:         A,
    statement:     String,
    params:        List[Parameter.Dynamic],
    dialect:       Dialect,
    hasValuesRows: Boolean
  ) extends Insert[A]:

    @targetName("combine")
    override def ++(sql: SQL): SQL = this.copy(statement = statement ++ sql.statement, params = params ++ sql.params)

    override def ignore: Insert[A] = this.copy(statement = withIgnore(statement))

  case class DuplicateKeyUpdate[A](table: A, statement: String, params: List[Parameter.Dynamic]) extends Command:

    @targetName("combine")
    override def ++(sql: SQL): SQL = this.copy(statement = statement ++ sql.statement, params = params ++ sql.params)

  /** `(columns) VALUES (?,...),...` for `rows` rows of `columns`. */
  private[statement] def valuesClause(columns: Column[?], rows: Int): String =
    s"(${ columns.name }) VALUES ${ List.fill(rows)(s"(${ List.fill(columns.values)("?").mkString(",") })").mkString(",") }"

  /** The parameters of `values`, encoded by `columns`, in order. */
  private[statement] def encodeAll[B](columns: Column[B], values: NonEmptyList[B]): List[Parameter.Dynamic] =
    values.toList.flatMap(value => Parameter.Dynamic.many(columns.encoder.encode(value)))

  private def withIgnore(statement: String): String =
    if statement.startsWith("INSERT INTO ") then s"INSERT IGNORE INTO ${ statement.stripPrefix("INSERT INTO ") }"
    else statement

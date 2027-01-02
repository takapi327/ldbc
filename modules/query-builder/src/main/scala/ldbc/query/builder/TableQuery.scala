/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.builder

import scala.deriving.Mirror

import ldbc.dsl.codec.*
import ldbc.dsl.Parameter

import ldbc.statement.{ TableQuery as AbstractTableQuery, * }

case class TableQueryImpl[A <: SharedTable & AbstractTable[?], B <: Product](
  table:   A,
  column:  Column[AbstractTableQuery.Extract[A]],
  name:    String,
  params:  List[Parameter.Dynamic],
  dialect: Dialect
) extends AbstractTableQuery[A, Table.Opt[AbstractTableQuery.Extract[A]]]:

  override private[ldbc] def toOption: AbstractTableQuery[A, Table.Opt[AbstractTableQuery.Extract[A]]] =
    val columnOpt =
      val alias = table.columns.flatMap(_.alias).mkString(", ")
      Column.Impl[Option[B]](
        table.columns.map(_.name).mkString(", "),
        if alias.isEmpty then None else Some(alias),
        Column.optionalRow(column).asInstanceOf[Decoder[Option[B]]],
        column.opt.encoder.asInstanceOf[Encoder[Option[B]]],
        Some(table.columns.length),
        Some(table.columns.map(column => s"${ column.name } = ?").mkString(", "))
      )

    val opt = OptionalTable[AbstractTableQuery.Extract[A]](
      name,
      table.columns,
      table.fieldNames,
      columnOpt.asInstanceOf[Column[Option[AbstractTableQuery.Extract[A]]]]
    )
    TableQueryOpt[A, Table.Opt[AbstractTableQuery.Extract[A]]](opt, opt.*, opt.$name, params, dialect)
      .asInstanceOf[AbstractTableQuery[A, Table.Opt[AbstractTableQuery.Extract[A]]]]

case class TableQueryOpt[A, O](
  table:   O,
  column:  Column[AbstractTableQuery.Extract[O]],
  name:    String,
  params:  List[Parameter.Dynamic],
  dialect: Dialect
) extends AbstractTableQuery[O, A]:

  override private[ldbc] def toOption: AbstractTableQuery[O, A] = this

object TableQuery:

  /**
   * Creates a query for the table of `P`, rendered as MySQL.
   *
   * Import an entry point instead, which renders the dialect of the database: `import ldbc.query.builder.mysql.*` for
   * MySQL or `import ldbc.query.builder.mariadb.*` for MariaDB.
   */
  @deprecated(
    "Import ldbc.query.builder.mysql.* (or ldbc.query.builder.mariadb.*) instead of ldbc.query.builder.*, and use the TableQuery it provides",
    "0.10.0"
  )
  def apply[P <: Product](using
    table:  Table[P],
    mirror: Mirror.ProductOf[P]
  ): AbstractTableQuery[Table[P], Table.Opt[P]] =
    of[P](Dialect.MySQL)

  /** Creates a query for the table of `P`, rendered in `dialect`. */
  private[builder] def of[P <: Product](dialect: Dialect)(using
    table:  Table[P],
    mirror: Mirror.ProductOf[P]
  ): AbstractTableQuery[Table[P], Table.Opt[P]] =
    TableQueryImpl[Table[P], P](table, table.*, table.$name, List.empty, dialect)

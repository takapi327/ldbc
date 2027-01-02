/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.schema

import scala.compiletime.constValueTuple
import scala.deriving.Mirror
import scala.quoted.*

import ldbc.dsl.Parameter

import ldbc.statement.{ TableQuery as AbstractTableQuery, * }

case class TableQueryImpl[A <: Table[?]](
  table:      A,
  column:     Column[AbstractTableQuery.Extract[A]],
  name:       String,
  params:     List[Parameter.Dynamic],
  fieldNames: List[String],
  dialect:    Dialect
) extends AbstractTableQuery[A, Table.Opt[AbstractTableQuery.Extract[A]]]:

  override private[ldbc] def toOption: AbstractTableQuery[A, Table.Opt[AbstractTableQuery.Extract[A]]] =
    val columnOpt = Column.Impl[Option[AbstractTableQuery.Extract[A]]](
      column.name,
      column.alias,
      Column.optionalRow(column),
      column.opt.encoder,
      Some(column.values),
      Some(column.updateStatement)
    )
    val opt = OptionalTable[AbstractTableQuery.Extract[A]](
      name,
      column.list,
      fieldNames,
      columnOpt
    )

    TableQueryOpt[A, Table.Opt[AbstractTableQuery.Extract[A]]](opt, opt.*, name, params, dialect)
      .asInstanceOf[AbstractTableQuery[A, Table.Opt[AbstractTableQuery.Extract[A]]]]

  private def createStatement(ifNotExists: Boolean): Schema.DDL =
    val columns =
      if column.list.nonEmpty then Some(column.list.map(_.statement).mkString(",\n  "))
      else None
    val keys =
      if table.keys.nonEmpty then Some(table.keys.map(_.queryString).mkString(",\n  "))
      else None
    val settings  = List(columns, keys).flatten.mkString(",\n  ")
    val statement = s"CREATE TABLE ${ if ifNotExists then "IF NOT EXISTS " else "" }`$name` (\n  $settings\n)"
    Schema.DDL(statement)

  override def schema: Schema = Schema(
    create            = createStatement(false),
    createIfNotExists = createStatement(true),
    drop              = Schema.DDL(s"DROP TABLE `$name`"),
    dropIfExists      = Schema.DDL(s"DROP TABLE IF EXISTS `$name`"),
    truncate          = Schema.DDL(s"TRUNCATE TABLE `$name`")
  )

private[ldbc] case class TableQueryOpt[A, O](
  table:   O,
  column:  Column[AbstractTableQuery.Extract[O]],
  name:    String,
  params:  List[Parameter.Dynamic],
  dialect: Dialect
) extends AbstractTableQuery[O, A]:

  override private[ldbc] def toOption: AbstractTableQuery[O, A] = this

object TableQuery:

  type Extract[T] = T match
    case Table[t]       => t
    case Table[t] *: tn => t *: Extract[tn]

  /**
   * Creates a query for `table`, rendered as MySQL.
   *
   * Import an entry point instead, which renders the dialect of the database: `import ldbc.schema.mysql.*` for MySQL
   * or `import ldbc.schema.mariadb.*` for MariaDB.
   */
  @deprecated(
    "Import ldbc.schema.mysql.* (or ldbc.schema.mariadb.*) instead of ldbc.schema.*, and use the TableQuery it provides",
    "0.10.0"
  )
  inline def apply[E, T <: Table[E]](table: T)(using mirror: Mirror.ProductOf[E]): AbstractTableQuery[T, Table.Opt[E]] =
    of[E, T](table, Dialect.MySQL)

  /**
   * Creates a query for the table class `T`, rendered as MySQL.
   *
   * Import an entry point instead, which renders the dialect of the database: `import ldbc.schema.mysql.*` for MySQL
   * or `import ldbc.schema.mariadb.*` for MariaDB.
   */
  @deprecated(
    "Import ldbc.schema.mysql.* (or ldbc.schema.mariadb.*) instead of ldbc.schema.*, and use the TableQuery it provides",
    "0.10.0"
  )
  inline def apply[T <: Table[?]]: AbstractTableQuery[T, Table.Opt[Extract[T]]] = derive[T](Dialect.MySQL)

  /** Creates a query for `table`, rendered in `dialect`. */
  private[ldbc] inline def of[E, T <: Table[E]](table: T, dialect: Dialect)(using
    mirror: Mirror.ProductOf[E]
  ): AbstractTableQuery[T, Table.Opt[E]] =
    TableQueryImpl[T](
      table,
      table.*,
      table.$name,
      List.empty,
      constValueTuple[mirror.MirroredElemLabels].toList.map(_.toString),
      dialect
    )

  /** Creates a query for the table class `T`, rendered in `dialect`. */
  private[ldbc] inline def derive[T <: Table[?]](
    inline dialect: Dialect
  ): AbstractTableQuery[T, Table.Opt[Extract[T]]] =
    ${ applyImpl[T]('dialect) }

  private def applyImpl[T <: Table[?]](dialect: Expr[Dialect])(using
    quotes: Quotes,
    tpe:    Type[T]
  ): Expr[AbstractTableQuery[T, Table.Opt[Extract[T]]]] =
    import quotes.reflect.*
    val tableType = TypeRepr.of[T]
    val table     = Select
      .unique(New(TypeIdent(tableType.typeSymbol)), "<init>")
      .appliedToArgs(List.empty)
      .asExprOf[T]

    tableType.baseType(TypeRepr.of[Table[?]].typeSymbol) match
      case AppliedType(_, List(element)) =>
        element.asType match
          case '[e] =>
            val mirror = Expr.summon[Mirror.ProductOf[e]].getOrElse {
              report.errorAndAbort(s"${ Type.show[e] } must be a case class to be the model of a table")
            }
            '{
              of[e, Table[e]](${ table.asExprOf[Table[e]] }, $dialect)(using $mirror)
                .asInstanceOf[AbstractTableQuery[T, Table.Opt[Extract[T]]]]
            }
      case _ => report.errorAndAbort(s"${ tableType.show } does not extend ldbc.schema.Table")

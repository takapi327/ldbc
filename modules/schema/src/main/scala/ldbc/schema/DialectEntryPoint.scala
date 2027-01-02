/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.schema

import scala.deriving.Mirror

import ldbc.dsl.*
import ldbc.dsl.syntax.HelperFunctionsSyntax

import ldbc.statement.{ Dialect, Schema, TableQuery as AbstractTableQuery }

/**
 * The imports of the schema for one database. Every table created with the `TableQuery` of an entry point renders its
 * queries in that database's [[ldbc.statement.Dialect]].
 */
sealed trait DialectEntryPoint extends Alias, DataTypes, HelperFunctionsSyntax:

  export ldbc.schema.{
    Character,
    Collate,
    DataType,
    DataTypeColumn,
    Default,
    Index,
    Key,
    PrimaryKey,
    Reference,
    Table,
    UniqueKey
  }

  implicit final def schemaDDLOps(ddl: Schema.DDL): DBIO[Array[Int]] =
    DBIO.sequence(ddl.statements)

/**
 * The schema for MySQL 8.0.19 or later.
 *
 * {{{
 *   import ldbc.schema.mysql.*
 *
 *   val city = TableQuery[CityTable]
 * }}}
 */
object mysql extends DialectEntryPoint:

  /** Creates queries for tables, rendered as MySQL. */
  object TableQuery:

    /** Creates a query for `table`. */
    inline def apply[E, T <: Table[E]](table: T)(using
      mirror: Mirror.ProductOf[E]
    ): AbstractTableQuery[T, Table.Opt[E]] =
      ldbc.schema.TableQuery.of[E, T](table, Dialect.MySQL)

    /** Creates a query for the table class `T`. */
    inline def apply[T <: Table[?]]: AbstractTableQuery[T, Table.Opt[ldbc.schema.TableQuery.Extract[T]]] =
      ldbc.schema.TableQuery.derive[T](Dialect.MySQL)

/**
 * The schema for MariaDB, and for MySQL before 8.0.19.
 *
 * {{{
 *   import ldbc.schema.mariadb.*
 *
 *   val city = TableQuery[CityTable]
 * }}}
 */
object mariadb extends DialectEntryPoint:

  /** Creates queries for tables, rendered as MariaDB. */
  object TableQuery:

    /** Creates a query for `table`. */
    inline def apply[E, T <: Table[E]](table: T)(using
      mirror: Mirror.ProductOf[E]
    ): AbstractTableQuery[T, Table.Opt[E]] =
      ldbc.schema.TableQuery.of[E, T](table, Dialect.MariaDB)

    /** Creates a query for the table class `T`. */
    inline def apply[T <: Table[?]]: AbstractTableQuery[T, Table.Opt[ldbc.schema.TableQuery.Extract[T]]] =
      ldbc.schema.TableQuery.derive[T](Dialect.MariaDB)

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.builder

import scala.deriving.Mirror

import ldbc.dsl.syntax.HelperFunctionsSyntax

import ldbc.statement.{ Dialect, TableQuery as AbstractTableQuery }

/**
 * The imports of the query builder for one database. Every table created with its [[TableQuery]] renders its queries
 * in that database's [[ldbc.statement.Dialect]].
 */
sealed trait DialectEntryPoint(dialect: Dialect) extends HelperFunctionsSyntax:

  export ldbc.query.builder.{ Column, Table }

  type TableQuery[T] = AbstractTableQuery[Table[T], Table.Opt[T]]

  /** Creates queries for tables, rendered in the dialect of this entry point. */
  object TableQuery:

    /** Creates a query for the table of `P`. */
    def apply[P <: Product](using table: Table[P], mirror: Mirror.ProductOf[P]): TableQuery[P] =
      ldbc.query.builder.TableQuery.of[P](dialect)

/**
 * The query builder for MySQL 8.0.19 or later.
 *
 * {{{
 *   import ldbc.query.builder.mysql.*
 *
 *   case class City(id: Long, name: String) derives Table
 *   val city = TableQuery[City]
 * }}}
 */
object mysql extends DialectEntryPoint(Dialect.MySQL)

/**
 * The query builder for MariaDB, and for MySQL before 8.0.19.
 *
 * {{{
 *   import ldbc.query.builder.mariadb.*
 *
 *   case class City(id: Long, name: String) derives Table
 *   val city = TableQuery[City]
 * }}}
 */
object mariadb extends DialectEntryPoint(Dialect.MariaDB)

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

/**
 * The SQL dialect a query is written in.
 *
 * The query builders render SQL for the database a table is declared for. A table takes its dialect from the entry
 * point it is created with, such as `ldbc.query.builder.mysql` or `ldbc.query.builder.mariadb`, and every query built
 * from it, including joins and subqueries, renders in that dialect.
 *
 * MySQL and MariaDB accept the same SQL for most queries. They differ in newer syntax, such as the row alias of
 * `INSERT ... ON DUPLICATE KEY UPDATE`, which MySQL 8.0.19 and later supports and MariaDB does not.
 */
enum Dialect:

  /** MySQL 8.0.19 or later. */
  case MySQL

  /** MariaDB, and MySQL before 8.0.19. */
  case MariaDB

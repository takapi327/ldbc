/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.dialect

import ldbc.dsl.codec.Codec

import ldbc.statement.Dialect

import ldbc.query.builder.mariadb.*

class MariaDBDialectTest extends munit.FunSuite:

  case class City(id: Long, name: String, @Column("country_code") countryCode: String) derives Codec, Table
  case class Country(code: String, name: String) derives Codec, Table

  private val city    = TableQuery[City]
  private val country = TableQuery[Country]

  test("a table created from the mariadb entry point is rendered as MariaDB") {
    assertEquals(city.dialect, Dialect.MariaDB)
  }

  test("the entry point provides Table, the Column annotation and the helper functions") {
    assertEquals(city.select(_.countryCode).statement, "SELECT city.`country_code` FROM city")
    assertEquals(sql"SELECT 1".statement, "SELECT 1")
  }

  test("every query of the SELECT chain keeps the dialect of its table") {
    val select = city.select(_.name)
    assertEquals(select.dialect, Dialect.MariaDB)
    assertEquals(select.where(_.id === 1L).dialect, Dialect.MariaDB)
    assertEquals(select.groupBy(_.name).having(_.name === "Tokyo").dialect, Dialect.MariaDB)
    assertEquals(select.orderBy(_.name.asc).limit(1).offset(1).dialect, Dialect.MariaDB)
  }

  test("a join and a subquery keep the dialect of their tables") {
    val join = city.join(country).on((c, co) => c.countryCode === co.code)
    assertEquals(join.dialect, Dialect.MariaDB)
    assertEquals(join.select((c, co) => (c.name, co.name)).dialect, Dialect.MariaDB)
    assertEquals(city.select(c => (name = c.name)).asTable("t").dialect, Dialect.MariaDB)
  }

  test("a join takes the dialect of its left table") {
    val mysqlCity = ldbc.query.builder.mysql.TableQuery[City]
    assertEquals(mysqlCity.join(country).on((c, co) => c.countryCode === co.code).dialect, Dialect.MySQL)
    assertEquals(country.join(mysqlCity).on((co, c) => co.code === c.countryCode).dialect, Dialect.MariaDB)
  }

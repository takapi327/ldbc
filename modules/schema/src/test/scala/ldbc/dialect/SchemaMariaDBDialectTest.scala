/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dialect

import ldbc.statement.Dialect

import ldbc.schema.mariadb.*

class SchemaMariaDBDialectTest extends munit.FunSuite:

  case class City(id: Long, name: String, countryCode: String)
  case class Country(code: String, name: String)

  class CityTable extends Table[City]("city"):
    def id:          Column[Long]   = column[Long]("id", BIGINT, AUTO_INCREMENT, PRIMARY_KEY)
    def name:        Column[String] = column[String]("name", VARCHAR(35))
    def countryCode: Column[String] = column[String]("country_code", CHAR(3))

    override def * : Column[City] = (id *: name *: countryCode).to[City]

  class CountryTable extends Table[Country]("country"):
    def code: Column[String] = column[String]("code", CHAR(3), PRIMARY_KEY)
    def name: Column[String] = column[String]("name", VARCHAR(52))

    override def * : Column[Country] = (code *: name).to[Country]

  private val city    = TableQuery[CityTable]
  private val country = TableQuery[Country, CountryTable](new CountryTable)

  test("a table created from the mariadb entry point is rendered as MariaDB") {
    assertEquals(city.dialect, Dialect.MariaDB)
    assertEquals(country.dialect, Dialect.MariaDB)
  }

  test("the entry point provides the table, the data types, the keys and the DDL") {
    assertEquals(city.select(_.countryCode).statement, "SELECT city.`country_code` FROM city")
    assert(city.schema.create.statements.head.contains("`id` BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY"))
  }

  test("every query of the SELECT chain keeps the dialect of its table") {
    val select = city.select(_.name)
    assertEquals(select.where(_.id === 1L).dialect, Dialect.MariaDB)
    assertEquals(select.groupBy(_.name).having(_.name === "Tokyo").dialect, Dialect.MariaDB)
    assertEquals(select.orderBy(_.name.asc).limit(1).offset(1).dialect, Dialect.MariaDB)
  }

  test("a join and its optional side keep the dialect of the left table") {
    val join = city.leftJoin(country).on((c, co) => c.countryCode === co.code)
    assertEquals(join.dialect, Dialect.MariaDB)
    assertEquals(join.select((c, co) => (c.name, co.name)).dialect, Dialect.MariaDB)
  }

  test("an upsert refers to the row that was going to be inserted in the way of MariaDB") {
    val upsert = (city += City(1L, "Tokyo", "JPN")).onDuplicateKeyUpdate((c, incoming) => c.name := incoming(c.name))
    assertEquals(
      upsert.statement,
      "INSERT INTO city (`id`, `name`, `country_code`) VALUES (?,?,?) ON DUPLICATE KEY UPDATE `name` = VALUES(`name`)"
    )
  }

  test("ignore and replace are rendered for the table") {
    assertEquals(
      (city += City(1L, "Tokyo", "JPN")).ignore.statement,
      "INSERT IGNORE INTO city (`id`, `name`, `country_code`) VALUES (?,?,?)"
    )
    assertEquals(
      city.replace((1L, "Tokyo", "JPN")).statement,
      "REPLACE INTO city (`id`, `name`, `country_code`) VALUES (?,?,?)"
    )
  }

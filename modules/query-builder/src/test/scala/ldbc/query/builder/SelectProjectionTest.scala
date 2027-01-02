/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.builder

import ldbc.dsl.codec.Codec

import ldbc.statement.Select

class SelectProjectionTest extends munit.FunSuite:

  case class City(id: Long, name: String, countryCode: String)
  object City:
    given Codec[City] = Codec.derived[City]
    given Table[City] = Table.derived[City]

  case class Country(code: String, name: String)
  object Country:
    given Codec[Country] = Codec.derived[Country]
    given Table[Country] = Table.derived[Country]

  case class CityName(id: String, name: String)

  private val city    = mysql.TableQuery[City]
  private val country = mysql.TableQuery[Country]

  test("a named tuple of columns selects a named tuple, with each name as the column alias") {
    val query: Select[?, (id: Long, name: String)] = city.select(c => (id = c.id, name = c.name))
    assertEquals(query.statement, "SELECT city.`id` AS `id`, city.`name` AS `name` FROM city")
  }

  test("a tuple of columns selects a tuple") {
    val query: Select[?, (Long, String)] = city.select(c => (c.id, c.name))
    assertEquals(query.statement, "SELECT city.`id`, city.`name` FROM city")
  }

  test("a single column, columns combined with *:, and the whole table select as before") {
    val single:  Select[?, String]         = city.select(_.name)
    val twiddle: Select[?, (Long, String)] = city.select(c => c.id *: c.name)
    val table:   Select[?, City]           = city.select(c => c)
    assertEquals(single.statement, "SELECT city.`name` FROM city")
    assertEquals(twiddle.statement, "SELECT city.`id`, city.`name` FROM city")
    assertEquals(table.statement, city.selectAll.statement)
  }

  test("a named tuple can mix aggregates and whole tables, and only single columns get an alias") {
    val query: Select[?, (city: City, cities: Int)] = city.select(c => (city = c, cities = c.id.count))
    assertEquals(
      query.statement,
      "SELECT city.`id`, city.`name`, city.`country_code`, COUNT(city.`id`) AS `cities` FROM city"
    )
  }

  test("the optional side of a left join selects optional values, by column and by table") {
    val join = city.leftJoin(country).on((c, co) => c.countryCode === co.code)
    val byColumn: Select[?, (city: String, country: Option[String])] =
      join.select((c, co) => (city = c.name, country = co.name))
    val byTable: Select[?, (city: City, country: Option[Country])] =
      join.select((c, co) => (city = c, country = co))
    assert(byColumn.statement.startsWith("SELECT city.`name` AS `city`, country.`name` AS `country` FROM"))
    assert(byTable.statement.startsWith("SELECT city.`id`, city.`name`, city.`country_code`, country.`code`"))
  }

  test("the result type of a projection is reported as the concrete named tuple") {
    val errors = compileErrors("city.select(c => (id = c.id, name = c.name)).query.as[CityName]")
    assert(errors.contains("(id : Long, name : String)"), errors)
  }

  test("a named tuple and a tuple of one element select one value") {
    val named: Select[?, (name: String)] = city.select(c => (name = c.name))
    val tuple: Select[?, Tuple1[String]] = city.select(c => Tuple1(c.name))
    assertEquals(named.statement, "SELECT city.`name` AS `name` FROM city")
    assertEquals(tuple.statement, "SELECT city.`name` FROM city")
  }

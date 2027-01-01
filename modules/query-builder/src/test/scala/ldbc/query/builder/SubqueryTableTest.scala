/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.builder

import ldbc.dsl.codec.Codec

import ldbc.statement.Select

class SubqueryTableTest extends munit.FunSuite:

  case class City(id: Long, name: String, countryCode: String, population: Int)
  object City:
    given Codec[City] = Codec.derived[City]
    given Table[City] = Table.derived[City]

  case class Country(code: String, name: String)
  object Country:
    given Codec[Country] = Codec.derived[Country]
    given Table[Country] = Table.derived[Country]

  private val city    = mysql.TableQuery[City]
  private val country = mysql.TableQuery[Country]

  private val stats =
    city.select(c => (code = c.countryCode, cities = c.id.count)).groupBy(_.countryCode).asTable("stats")

  test("a subquery is joined as a table whose columns are the names of its named tuple") {
    val query: Select[?, (name: String, cities: Int)] =
      country.join(stats).on((co, s) => co.code === s.code).select((co, s) => (name = co.name, cities = s.cities))
    assertEquals(
      query.statement,
      "SELECT country.`name` AS `name`, stats.`cities` AS `cities` FROM country JOIN " +
        "(SELECT city.`country_code` AS `code`, COUNT(city.`id`) AS `cities` FROM city GROUP BY `country_code`) AS stats " +
        "ON country.`code` = stats.`code`"
    )
  }

  test("the values bound inside a subquery come before the values bound outside it") {
    val big   = city.select(c => (code = c.countryCode, name = c.name)).where(_.population > 1000).asTable("big")
    val query =
      country.join(big).on((co, b) => co.code === b.code).select((_, b) => b.name).where((co, _) => co.code === "JPN")
    assertEquals(query.params.map(_.value), List("1000", "JPN"))
    assert(query.statement.contains("WHERE city.`population` > ?) AS big"), query.statement)
  }

  test("a subquery can be the table of a query and select all of its columns") {
    val query: Select[?, (code: String, cities: Int)] = stats.selectAll
    assertEquals(
      query.statement,
      "SELECT stats.`code`, stats.`cities` FROM " +
        "(SELECT city.`country_code` AS `code`, COUNT(city.`id`) AS `cities` FROM city GROUP BY `country_code`) AS stats"
    )
  }

  test("the columns of a subquery on the optional side of a left join are optional") {
    val query: Select[?, (name: String, cities: Option[Int])] =
      country.leftJoin(stats).on((co, s) => co.code === s.code).select((co, s) => (name = co.name, cities = s.cities))
    assert(query.statement.contains("LEFT JOIN (SELECT"), query.statement)
  }

  test("a join with a subquery on its optional side can be followed by a right join") {
    val query = country
      .leftJoin(stats)
      .on((co, s) => co.code === s.code)
      .rightJoin(city)
      .on((_, s, c) => s.code === c.countryCode)
      .select((_, _, c) => c.name)
    assert(query.statement.contains("RIGHT JOIN city ON stats.`code` = city.`country_code`"), query.statement)
  }

  test("asTable rejects a named tuple with an element that spans several columns") {
    val error = intercept[IllegalArgumentException](
      city.select(c => (city = c, cities = c.id.count)).asTable("t")
    )
    assert(error.getMessage.contains("(city, cities)"), error.getMessage)
  }

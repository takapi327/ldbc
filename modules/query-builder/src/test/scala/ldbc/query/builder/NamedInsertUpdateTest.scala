/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.builder

import ldbc.dsl.codec.Codec

class NamedInsertUpdateTest extends munit.FunSuite:

  case class City(id: Long, name: String, population: Int)
  object City:
    given Codec[City] = Codec.derived[City]
    given Table[City] = Table.derived[City]

  private val city = mysql.TableQuery[City]

  test("a named tuple of columns inserts the values given by name, in the same statement as *:") {
    val named =
      city.insertInto(c => (name = c.name, population = c.population)).values((name = "Tokyo", population = 1))
    val twiddle = city.insertInto(c => c.name *: c.population).values(("Tokyo", 1))
    assertEquals(named.statement, "INSERT INTO city (`name`, `population`) VALUES (?,?)")
    assertEquals(named.statement, twiddle.statement)
    assertEquals(named.params.map(_.value), List("Tokyo", "1"))
  }

  test("a named tuple of columns updates the values given by name, in the same statement as *:") {
    val named   = city.update(c => (name = c.name, population = c.population))((name = "Tokyo", population = 1))
    val twiddle = city.update(c => c.name *: c.population)(("Tokyo", 1))
    assertEquals(named.statement, "UPDATE city SET `name` = ?, `population` = ?")
    assertEquals(named.statement, twiddle.statement)
    assertEquals(named.params.map(_.value), List("Tokyo", "1"))
  }

  test("values whose names are in a different order from the columns do not compile") {
    val insert = compileErrors(
      "city.insertInto(c => (name = c.name, population = c.population)).values((population = 1, name = \"Tokyo\"))"
    )
    val update = compileErrors(
      "city.update(c => (name = c.name, population = c.population))((population = 1, name = \"Tokyo\"))"
    )
    assert(insert.contains("(name : String, population : Int)"), insert)
    assert(update.contains("Required: (name : String, population : Int)"), update)
  }

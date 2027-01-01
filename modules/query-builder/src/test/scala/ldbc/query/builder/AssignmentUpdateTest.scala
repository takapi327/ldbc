/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.builder

import ldbc.dsl.codec.Codec

class AssignmentUpdateTest extends munit.FunSuite:

  case class City(id: Long, name: String, district: String, population: Int)
  object City:
    given Codec[City] = Codec.derived[City]
    given Table[City] = Table.derived[City]

  private val city = mysql.TableQuery[City]

  test("a column is updated with an expression of its own value") {
    val update = city.update(c => c.population := c.population + 1).where(_.id === 1L)
    assertEquals(update.statement, "UPDATE city SET `population` = `population` + ? WHERE city.`id` = ?")
    assertEquals(update.params.map(_.value), List("1", "1"))
  }

  test("several assignments, of expressions and of values, are set in order") {
    val update = city.update(c => (c.population := c.population * 2, c.district := "Tokyo-to"))
    assertEquals(update.statement, "UPDATE city SET `population` = `population` * ?, `district` = ?")
    assertEquals(update.params.map(_.value), List("2", "Tokyo-to"))
  }

  test("an assignment can be added to an update with set") {
    val update = city.update(_.name)("Tokyo").set(c => c.population := c.population - 1)
    assertEquals(update.statement, "UPDATE city SET `name` = ?, `population` = `population` - ?")
    assertEquals(update.params.map(_.value), List("Tokyo", "1"))
  }

  test("an arithmetic expression with a value can be selected") {
    val select = city.select(c => (next = c.population + 1, half = c.population / 2))
    assertEquals(select.statement, "SELECT city.`population` + ? AS `next`, city.`population` / ? AS `half` FROM city")
    assertEquals(select.params.map(_.value), List("1", "2"))
  }

  test("an assignment of a value of another type does not compile") {
    val errors = compileErrors("""city.update(c => c.population := "many")""")
    assert(errors.nonEmpty, errors)
  }

  test("an arithmetic expression with a value can be compared in a where clause, binding its value first") {
    val select = city.select(_.name).where(c => c.population * 2 > 1000)
    assertEquals(select.statement, "SELECT city.`name` FROM city WHERE city.`population` * ? > ?")
    assertEquals(select.params.map(_.value), List("2", "1000"))
  }

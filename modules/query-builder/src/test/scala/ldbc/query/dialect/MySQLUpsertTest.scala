/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.dialect

import ldbc.dsl.codec.Codec

import ldbc.query.builder.mysql.*

class MySQLUpsertTest extends munit.FunSuite:

  case class City(id: Long, name: String, population: Int) derives Codec, Table

  private val city  = TableQuery[City]
  private val tokyo = City(1L, "Tokyo", 100)

  test("a column is updated with the value of the row that was going to be inserted") {
    val upsert = (city += tokyo).onDuplicateKeyUpdate(_.name)
    assertEquals(
      upsert.statement,
      "INSERT INTO city (`id`, `name`, `population`) VALUES (?,?,?) AS incoming ON DUPLICATE KEY UPDATE `name` = incoming.`name`"
    )
    assertEquals(upsert.params.map(_.value), List("1", "Tokyo", "100"))
  }

  test("several columns are updated with the values of the rows that were going to be inserted") {
    val upsert = city.insert((1L, "Tokyo", 100), (2L, "Osaka", 50)).onDuplicateKeyUpdate(c => c.name *: c.population)
    assertEquals(
      upsert.statement,
      "INSERT INTO city (`id`, `name`, `population`) VALUES (?,?,?),(?,?,?) AS incoming ON DUPLICATE KEY UPDATE `name` = incoming.`name`, `population` = incoming.`population`"
    )
  }

  test("assignments can combine the existing row, the incoming row and values") {
    val upsert = (city += tokyo).onDuplicateKeyUpdate((c, incoming) =>
      (c.population := c.population ++ incoming(c.population), c.name := incoming(c.name), c.id := c.id + 1L)
    )
    assertEquals(
      upsert.statement,
      "INSERT INTO city (`id`, `name`, `population`) VALUES (?,?,?) AS incoming ON DUPLICATE KEY UPDATE `population` = city.`population` + incoming.`population`, `name` = incoming.`name`, `id` = `id` + ?"
    )
    assertEquals(upsert.params.map(_.value), List("1", "Tokyo", "100", "1"))
  }

  test("an upsert of the columns given to insertInto renders the incoming row the same way") {
    val upsert = city.insertInto(c => (c.id, c.name)).values((1L, "Tokyo")).onDuplicateKeyUpdate(_.name)
    assertEquals(
      upsert.statement,
      "INSERT INTO city (`id`, `name`) VALUES (?,?) AS incoming ON DUPLICATE KEY UPDATE `name` = incoming.`name`"
    )
  }

  test("an upsert of INSERT ... SELECT refers to the incoming row with VALUES(), which has no row alias") {
    val upsert = city
      .insertInto(c => (c.id, c.name))
      .select(city.select(c => (c.id, c.name)).where(_.population > 10))
      .onDuplicateKeyUpdate(_.name)
    assertEquals(
      upsert.statement,
      "INSERT INTO city (`id`, `name`) SELECT city.`id`, city.`name` FROM city WHERE city.`population` > ? ON DUPLICATE KEY UPDATE `name` = VALUES(`name`)"
    )
  }

  test("ignore inserts with INSERT IGNORE, also with an upsert") {
    assertEquals(
      (city += tokyo).ignore.statement,
      "INSERT IGNORE INTO city (`id`, `name`, `population`) VALUES (?,?,?)"
    )
    assertEquals(
      city.insert((1L, "Tokyo", 100)).ignore.onDuplicateKeyUpdate(_.name).statement,
      "INSERT IGNORE INTO city (`id`, `name`, `population`) VALUES (?,?,?) AS incoming ON DUPLICATE KEY UPDATE `name` = incoming.`name`"
    )
  }

  test("replace takes the values as insert does") {
    val replace = city.replace((1L, "Tokyo", 100), (2L, "Osaka", 50))
    assertEquals(replace.statement, "REPLACE INTO city (`id`, `name`, `population`) VALUES (?,?,?),(?,?,?)")
    assertEquals(replace.params.map(_.value), List("1", "Tokyo", "100", "2", "Osaka", "50"))
  }

  test("replaceInto takes the values of the given columns") {
    val replace = city.replaceInto(c => (c.id, c.name)).values((1L, "Tokyo"))
    assertEquals(replace.statement, "REPLACE INTO city (`id`, `name`) VALUES (?,?)")
    assertEquals(replace.params.map(_.value), List("1", "Tokyo"))
  }

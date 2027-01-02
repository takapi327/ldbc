/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.dialect

import ldbc.dsl.codec.Codec

import ldbc.query.builder.mysql.*

class JsonFunctionTest extends munit.FunSuite:

  case class Settings(theme: String)

  given Codec.Json[Settings] = Codec.json[Settings](
    settings => s"""{"theme": "${ settings.theme }"}""",
    text => """"theme"\s*:\s*"([^"]*)"""".r.findFirstMatchIn(text).map(m => Settings(m.group(1))).toRight("no theme")
  )

  case class Profile(id: Long, settings: Settings, backup: Option[Settings], raw: String) derives Codec, Table

  private val profile = TableQuery[Profile]

  test("extract reads a scalar value at a path, with the quotes of a string removed") {
    val select = profile.select(_.settings.extract[String]("$.theme"))
    assertEquals(select.statement, "SELECT JSON_UNQUOTE(JSON_EXTRACT(profile.`settings`, ?)) FROM profile")
    assertEquals(select.params.map(_.value), List("$.theme"))
  }

  test("extractJson reads the JSON document at a path") {
    val select = profile.select(_.settings.extractJson[String]("$.tags"))
    assertEquals(select.statement, "SELECT JSON_EXTRACT(profile.`settings`, ?) FROM profile")
  }

  test("an extracted value can be named in a named tuple") {
    val select = profile.select(p => (id = p.id, theme = p.settings.extract[String]("$.theme")))
    assertEquals(
      select.statement,
      "SELECT profile.`id` AS `id`, JSON_UNQUOTE(JSON_EXTRACT(profile.`settings`, ?)) AS `theme` FROM profile"
    )
  }

  test("an extracted value can be compared in WHERE, after the parameters of the path") {
    val select = profile.select(_.id).where(_.settings.extract[Int]("$.size") > 10)
    assertEquals(
      select.statement,
      "SELECT profile.`id` FROM profile WHERE JSON_UNQUOTE(JSON_EXTRACT(profile.`settings`, ?)) > ?"
    )
    assertEquals(select.params.map(_.value), List("$.size", "10"))
  }

  test("contains and containsPath are conditions of WHERE") {
    assertEquals(
      profile.select(_.id).where(_.settings.contains("\"kotlin\"", "$.tags")).statement,
      "SELECT profile.`id` FROM profile WHERE JSON_CONTAINS(profile.`settings`, ?, ?)"
    )
    assertEquals(
      profile.select(_.id).where(_.settings.contains("""{"theme": "dark"}""")).statement,
      "SELECT profile.`id` FROM profile WHERE JSON_CONTAINS(profile.`settings`, ?)"
    )
    val containsPath = profile.select(_.id).where(p => p.settings.containsPath("$.theme") && p.id === 1L)
    assertEquals(
      containsPath.statement,
      "SELECT profile.`id` FROM profile WHERE (JSON_CONTAINS_PATH(profile.`settings`, 'one', ?) AND profile.`id` = ?)"
    )
    assertEquals(containsPath.params.map(_.value), List("$.theme", "1"))
  }

  test("length counts the elements of the document or of the value at a path") {
    assertEquals(profile.select(_.settings.length).statement, "SELECT JSON_LENGTH(profile.`settings`) FROM profile")
    assertEquals(
      profile.select(_.settings.length("$.tags")).statement,
      "SELECT JSON_LENGTH(profile.`settings`, ?) FROM profile"
    )
  }

  test("set, replace and remove update a part of the document") {
    val update =
      profile.update(p => (p.settings := p.settings.set("$.theme", "dark"), p.backup := p.backup.remove("$.theme")))
    assertEquals(
      update.statement,
      "UPDATE profile SET `settings` = JSON_SET(`settings`, ?, ?), `backup` = JSON_REMOVE(`backup`, ?)"
    )
    assertEquals(update.params.map(_.value), List("$.theme", "dark", "$.theme"))
    assertEquals(
      profile.update(p => p.settings := p.settings.replace("$.size", 14)).where(_.id === 1L).statement,
      "UPDATE profile SET `settings` = JSON_REPLACE(`settings`, ?, ?) WHERE profile.`id` = ?"
    )
  }

  test("a String column that holds JSON gets the functions with asJson") {
    assertEquals(
      profile.select(_.raw.asJson.extract[String]("$.a")).statement,
      "SELECT JSON_UNQUOTE(JSON_EXTRACT(profile.`raw`, ?)) FROM profile"
    )
    assertEquals(
      profile.update(p => p.raw := p.raw.asJson.set("$.a", 1)).statement,
      "UPDATE profile SET `raw` = JSON_SET(`raw`, ?, ?)"
    )
  }

  test("a column that is not stored as JSON has no JSON functions") {
    assert(compileErrors("profile.select(_.raw.extract[String](\"$.a\"))").nonEmpty)
    assert(compileErrors("profile.select(_.id.extract[String](\"$.a\"))").nonEmpty)
  }

  test("functions that update a part of the document can be chained") {
    val update = profile.update(p => p.settings := p.settings.set("$.theme", "dark").remove("$.tags"))
    assertEquals(update.statement, "UPDATE profile SET `settings` = JSON_REMOVE(JSON_SET(`settings`, ?, ?), ?)")
    assertEquals(update.params.map(_.value), List("$.theme", "dark", "$.tags"))
  }

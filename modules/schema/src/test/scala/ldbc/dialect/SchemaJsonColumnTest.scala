/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dialect

import ldbc.dsl.codec.Codec

import ldbc.schema.mysql.*

class SchemaJsonColumnTest extends munit.FunSuite:

  case class Settings(theme: String)

  given Codec.Json[Settings] = Codec.json[Settings](
    settings => s"""{"theme": "${ settings.theme }"}""",
    text => """"theme"\s*:\s*"([^"]*)"""".r.findFirstMatchIn(text).map(m => Settings(m.group(1))).toRight("no theme")
  )

  case class Profile(id: Long, settings: Settings, extra: Option[String])

  class ProfileTable extends Table[Profile]("profile"):
    def id:       Column[Long]           = column[Long]("id", BIGINT, AUTO_INCREMENT, PRIMARY_KEY)
    def settings: Column[Settings]       = json()
    def extra:    Column[Option[String]] = column[Option[String]]("extra", JSON[Option[String]]())

    override def * : Column[Profile] = (id *: settings *: extra).to[Profile]

  private val profile = TableQuery[ProfileTable]

  test("a JSON column of a type with Codec.json, and of String, is declared as JSON") {
    val create = profile.schema.create.statements.head
    assert(create.contains("`settings` JSON NOT NULL"), create)
    assert(create.contains("`extra` JSON NULL"), create)
  }

  test("a value of a JSON column is bound as its JSON text") {
    val insert = profile += Profile(1L, Settings("dark"), Some("""[1, 2]"""))
    assertEquals(insert.statement, "INSERT INTO profile (`id`, `settings`, `extra`) VALUES (?,?,?)")
    assertEquals(insert.params.map(_.value), List("1", """{"theme": "dark"}""", "[1, 2]"))
  }

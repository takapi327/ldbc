/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl.codec

import cats.data.NonEmptyList

import munit.CatsEffectSuite

class EncoderTest extends CatsEffectSuite:

  private val string = Encoder[String]

  test("Encoder contramap should transform the input") {
    val long = string.contramap[Long](_.toString)
    assertEquals(long.encode(123L), Encoder.Encoded.Success(List("123")))
  }

  test("Encoder contraemap should handle Either transformations") {
    val longRight = string.contraemap[Long](long => Right(long.toString))
    val longLeft  = string.contraemap[Long](long => Left(long.toString))
    assertEquals(longRight.encode(123L), Encoder.Encoded.Success(List("123")))
    assertEquals(longLeft.encode(123L), Encoder.Encoded.Failure(NonEmptyList.of("123")))
  }

  test("Encoder opt should handle Option values") {
    val stringOpt: Encoder[Option[String]] = string.opt
    assertEquals(stringOpt.encode(None), Encoder.Encoded.Success(List(None)))
    assertEquals(stringOpt.encode(Some("test")), Encoder.Encoded.Success(List("test")))
  }

  test("Encoder derived should work with case classes") {
    case class User(id: Long, name: String)
    given Encoder[User] = Encoder.derived[User]
    val user            = User(1L, "test")
    assertEquals(
      Encoder[User].encode(user),
      Encoder.Encoded.Success(List(1, "test"))
    )
  }

  test("Encoder product should combine two encoders") {
    val tuple2 = Encoder[String].product(Encoder[Long])
    val tuple3 = Encoder[String].product(Encoder[Long]).product(Encoder[Int])
    assertEquals(tuple2.encode(("test", 123L)), Encoder.Encoded.Success(List("test", 123L)))
    assertEquals(tuple3.encode((("test", 123L), 456)), Encoder.Encoded.Success(List("test", 123L, 456)))
  }

  test("Encoder for tuple should work with predefined instances") {
    val tuple2 = Encoder[(String, Long)]
    val tuple3 = Encoder[(String, Long, Int)]
    assertEquals(tuple2.encode(("test", 123L)), Encoder.Encoded.Success(List("test", 123L)))
    assertEquals(tuple3.encode(("test", 123L, 456)), Encoder.Encoded.Success(List("test", 123L, 456)))
  }

  test("Encoder.Encoded product with success and failure should result in failure") {
    val success = Encoder.Encoded.Success(List("test"))
    val failure = Encoder.Encoded.Failure(NonEmptyList.of("test"))
    val result  = success.product(failure)
    assertEquals(result, Encoder.Encoded.Failure(NonEmptyList.of("test")))
  }

  test("Encoder.Encoded product with failure and success should result in failure") {
    val failure = Encoder.Encoded.Failure(NonEmptyList.of("test"))
    val success = Encoder.Encoded.Success(List("test"))
    val result  = failure.product(success)
    assertEquals(result, Encoder.Encoded.Failure(NonEmptyList.of("test")))
  }

  test("Encoder.Encoded product with two successes should combine their values") {
    val success1 = Encoder.Encoded.success(List("test1"))
    val success2 = Encoder.Encoded.success(List("test2"))
    val result   = success1.product(success2)
    assertEquals(result, Encoder.Encoded.Success(List("test1", "test2")))
  }

  test("Encoder.Encoded product with two failures should combine their error messages") {
    val failure1 = Encoder.Encoded.failure("test1")
    val failure2 = Encoder.Encoded.failure("test2")
    val result   = failure1.product(failure2)
    assertEquals(result, Encoder.Encoded.Failure(NonEmptyList.of("test2", "test1")))
  }

  test("Encoder for a named tuple encodes its elements in order") {
    assertEquals(
      Encoder[(id: Long, name: String)].encode((id = 1L, name = "test")),
      Encoder.Encoded.Success(List(1L, "test"))
    )
  }

  test("Codec for a named tuple is built from the codecs of its elements") {
    val codec = Codec[(id: Long, name: String)]
    assertEquals(codec.asEncoder.encode((id = 1L, name = "test")), Encoder.Encoded.Success(List(1L, "test")))
    assertEquals(codec.asDecoder.offset, 2)
  }

  /** A value stored as a JSON document in the tests of [[Codec.json]]. */
  private case class Person(name: String, age: Int)

  /** Reads and writes [[Person]] as JSON without a JSON library, in whatever order and spacing the server uses. */
  private val personCodec: Codec[Person] = Codec.json[Person](
    person => s"""{"name": "${ person.name }", "age": ${ person.age }}""",
    text =>
      (""""name"\s*:\s*"([^"]*)"""".r.findFirstMatchIn(text), """"age"\s*:\s*(\d+)""".r.findFirstMatchIn(text)) match
        case (Some(name), Some(age)) => Right(Person(name.group(1), age.group(1).toInt))
        case _                       => Left("the document has no name or age")
  )

  test("Codec.json writes a value as the JSON text of its encoder") {
    assertEquals(personCodec.encode(Person("東京", 20)), Encoder.Encoded.Success(List("""{"name": "東京", "age": 20}""")))
  }

  test("Codec.json reports an exception of its encoder as a failure") {
    val failing = Codec.json[Person](_ => throw new IllegalStateException("boom"), _ => Left("unused"))
    assertEquals(
      failing.encode(Person("Tokyo", 20)),
      Encoder.Encoded.Failure(NonEmptyList.one("Could not encode the value as a JSON document: boom"))
    )
  }

  test("Codec.json writes None of an optional value as NULL") {
    given Codec[Person] = personCodec
    assertEquals(Codec[Option[Person]].encode(None), Encoder.Encoded.Success(List(None)))
  }

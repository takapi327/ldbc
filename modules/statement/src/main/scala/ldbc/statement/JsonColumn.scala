/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

import scala.annotation.{ implicitNotFound, unused }

import ldbc.dsl.codec.{ Codec, Decoder, Encoder }
import ldbc.dsl.Parameter

/**
 * Evidence that the values of `A` are stored as JSON documents, which gives the columns of `A` the JSON functions.
 *
 * A type whose codec is a [[ldbc.dsl.codec.Codec.Json]], made with `Codec.json`, is stored as JSON, and so is an
 * `Option` of it. A `String` column that holds JSON gets the functions with `asJson`.
 */
@implicitNotFound(
  "The column of ${A} has no JSON functions, because ${A} is not stored as JSON. Give the codec of ${A} as a Codec.Json, made with Codec.json, or use asJson on a String column that holds JSON."
)
sealed trait JsonDocument[A]

object JsonDocument:

  private val instance: JsonDocument[Any] = new JsonDocument[Any] {}

  given [A](using @unused codec: Codec.Json[A]): JsonDocument[A] = instance.asInstanceOf[JsonDocument[A]]

  given option[A](using @unused document: JsonDocument[A]): JsonDocument[Option[A]] =
    instance.asInstanceOf[JsonDocument[Option[A]]]

/**
 * The JSON functions of a column that holds JSON documents. The functions are those that both MySQL and MariaDB have,
 * and every path is sent as a parameter.
 *
 * A function is written with the table name in SELECT and WHERE, and without it in the assignments of UPDATE, as the
 * arithmetic of columns is.
 */
final class JsonColumn[A] private[statement] (column: Column[A]):

  private def parameter(value: String): List[Parameter.Dynamic] =
    Parameter.Dynamic.many(Encoder[String].encode(value))

  private def qualified: String = column.alias.getOrElse(column.name)

  /**
   * The placeholder and the parameters of a scalar value. A Boolean is passed as the JSON text `true` or `false`
   * through `JSON_EXTRACT(?, '$')`, because the binary protocol sends it as the number 1 or 0, which JSON would store
   * as a number.
   */
  private def scalar[V](value: V, encoder: Encoder[V]): (String, List[Parameter.Dynamic]) =
    value match
      case boolean: Boolean => ("JSON_EXTRACT(?, '$')", parameter(if boolean then "true" else "false"))
      case _                => ("?", Parameter.Dynamic.many(encoder.encode(value)))

  private def function[T](render: String => String, parameters: List[Parameter.Dynamic])(using
    decoder: Decoder[T],
    encoder: Encoder[T]
  ): Column[T] =
    Column.Impl[T](
      render(column.name),
      Some(render(qualified)),
      decoder,
      encoder,
      params = column.parameters ++ parameters
    )

  /**
   * The scalar value at `path`, with the quotes of a string removed: `JSON_UNQUOTE(JSON_EXTRACT(column, path))`. It is
   * `NULL` when the path is missing, so use an `Option` for a path that may be missing.
   *
   * {{{
   *   TableQuery[Profile].select(_.settings.extract[String]("$.theme"))
   * }}}
   */
  def extract[T](path: String)(using codec: Codec[T]): Column[T] =
    function[T](c => s"JSON_UNQUOTE(JSON_EXTRACT($c, ?))", parameter(path))(using codec.asDecoder, codec.asEncoder)

  /**
   * The JSON document at `path`: `JSON_EXTRACT(column, path)`, read with the codec of `T`, such as a `Codec.json` or
   * `String` for its JSON text.
   */
  def extractJson[T](path: String)(using codec: Codec[T]): Column[T] =
    function[T](c => s"JSON_EXTRACT($c, ?)", parameter(path))(using codec.asDecoder, codec.asEncoder)

  /** The number of elements of the document: `JSON_LENGTH(column)`. */
  def length: Column[Int] =
    function[Int](c => s"JSON_LENGTH($c)", Nil)(using Decoder[Int], Encoder[Int])

  /** The number of elements of the value at `path`: `JSON_LENGTH(column, path)`. */
  def length(path: String): Column[Int] =
    function[Int](c => s"JSON_LENGTH($c, ?)", parameter(path))(using Decoder[Int], Encoder[Int])

  /**
   * The document with the value at `path` set to `value`, added if it is missing: `JSON_SET(column, path, value)`.
   *
   * {{{
   *   TableQuery[Profile].update(p => p.settings := p.settings.set("$.theme", "dark"))
   * }}}
   */
  def set[V <: JsonColumn.Scalar](path: String, value: V)(using encoder: Encoder[V]): Column[A] =
    val (placeholder, parameters) = scalar(value, encoder)
    function[A](c => s"JSON_SET($c, ?, $placeholder)", parameter(path) ++ parameters)(using
      column.decoder,
      column.encoder
    )

  /** The document with the existing value at `path` replaced by `value`: `JSON_REPLACE(column, path, value)`. */
  def replace[V <: JsonColumn.Scalar](path: String, value: V)(using encoder: Encoder[V]): Column[A] =
    val (placeholder, parameters) = scalar(value, encoder)
    function[A](c => s"JSON_REPLACE($c, ?, $placeholder)", parameter(path) ++ parameters)(using
      column.decoder,
      column.encoder
    )

  /**
   * The document with the JSON document of `value`, written with its `Codec.Json`, set at `path`, added if it is
   * missing: `JSON_SET(column, path, JSON_EXTRACT(value, '$'))`. The value is passed through `JSON_EXTRACT` so that it
   * is stored as a document, not as a string, in both MySQL and MariaDB.
   *
   * {{{
   *   TableQuery[Profile].update(p => p.settings := p.settings.setJson("$.backup", Settings("light")))
   * }}}
   */
  def setJson[V](path: String, value: V)(using codec: Codec.Json[V]): Column[A] =
    function[A](
      c => s"JSON_SET($c, ?, JSON_EXTRACT(?, '$$'))",
      parameter(path) ++ Parameter.Dynamic.many(codec.encode(value))
    )(using
      column.decoder,
      column.encoder
    )

  /**
   * The document with the existing value at `path` replaced by the JSON document of `value`, written with its
   * `Codec.Json`: `JSON_REPLACE(column, path, JSON_EXTRACT(value, '$'))`.
   */
  def replaceJson[V](path: String, value: V)(using codec: Codec.Json[V]): Column[A] =
    function[A](
      c => s"JSON_REPLACE($c, ?, JSON_EXTRACT(?, '$$'))",
      parameter(path) ++ Parameter.Dynamic.many(codec.encode(value))
    )(using column.decoder, column.encoder)

  /** The document with the values at `path` and `paths` removed: `JSON_REMOVE(column, path, ...)`. */
  def remove(path: String, paths: String*): Column[A] =
    val all = path +: paths
    function[A](c => s"JSON_REMOVE($c, ${ all.map(_ => "?").mkString(", ") })", all.toList.flatMap(parameter))(using
      column.decoder,
      column.encoder
    )

  /**
   * Whether the document contains `candidate`, a JSON text: `JSON_CONTAINS(column, candidate)`.
   *
   * {{{
   *   TableQuery[Profile].selectAll.where(_.settings.contains("""{"theme": "dark"}"""))
   * }}}
   */
  def contains(candidate: String): Expression =
    Expression.Function(s"JSON_CONTAINS($qualified, ?)", column.parameters ++ parameter(candidate))

  /** Whether the value at `path` contains `candidate`, a JSON text: `JSON_CONTAINS(column, candidate, path)`. */
  def contains(candidate: String, path: String): Expression =
    Expression.Function(
      s"JSON_CONTAINS($qualified, ?, ?)",
      column.parameters ++ parameter(candidate) ++ parameter(path)
    )

  /**
   * Whether the document and `candidate`, a JSON text, have an element or a key and value in common:
   * `JSON_OVERLAPS(column, candidate)`.
   */
  def overlaps(candidate: String): Expression =
    Expression.Function(s"JSON_OVERLAPS($qualified, ?)", column.parameters ++ parameter(candidate))

  /**
   * Whether the value at `path` and `candidate`, a JSON text, have an element or a key and value in common:
   * `JSON_OVERLAPS(JSON_EXTRACT(column, path), candidate)`.
   *
   * {{{
   *   TableQuery[Profile].selectAll.where(_.settings.overlaps("""["scala", "kotlin"]""", "$.tags"))
   * }}}
   */
  def overlaps(candidate: String, path: String): Expression =
    Expression.Function(
      s"JSON_OVERLAPS(JSON_EXTRACT($qualified, ?), ?)",
      column.parameters ++ parameter(path) ++ parameter(candidate)
    )

  /**
   * Whether `value` is an element of the array at `path`, as `MEMBER OF` of MySQL. It is written as
   * `JSON_CONTAINS(column, JSON_ARRAY(value), path)`, which means the same and which MariaDB also has. The value is a
   * scalar, so a string is given without quotes.
   *
   * {{{
   *   TableQuery[Profile].selectAll.where(_.settings.memberOf("$.tags", "kotlin"))
   * }}}
   */
  def memberOf[V <: JsonColumn.Scalar](path: String, value: V)(using encoder: Encoder[V]): Expression =
    val (placeholder, parameters) = scalar(value, encoder)
    Expression.Function(
      s"JSON_CONTAINS($qualified, JSON_ARRAY($placeholder), ?)",
      column.parameters ++ parameters ++ parameter(path)
    )

  /** Whether `value` is an element of the document, an array: `JSON_CONTAINS(column, JSON_ARRAY(value))`. */
  def memberOf[V <: JsonColumn.Scalar](value: V)(using encoder: Encoder[V]): Expression =
    val (placeholder, parameters) = scalar(value, encoder)
    Expression.Function(s"JSON_CONTAINS($qualified, JSON_ARRAY($placeholder))", column.parameters ++ parameters)

  /** Whether the document has a value at `path`: `JSON_CONTAINS_PATH(column, 'one', path)`. */
  def containsPath(path: String): Expression =
    Expression.Function(s"JSON_CONTAINS_PATH($qualified, 'one', ?)", column.parameters ++ parameter(path))

object JsonColumn:

  /** The values that the JSON functions can set, which are stored as the JSON scalar of the same value. */
  type Scalar = String | Int | Long | Double | BigDecimal | Boolean

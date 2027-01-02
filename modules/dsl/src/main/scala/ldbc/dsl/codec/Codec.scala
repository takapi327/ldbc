/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl.codec

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.*

import scala.annotation.implicitNotFound
import scala.compiletime.constValue
import scala.deriving.Mirror
import scala.reflect.Enum
import scala.util.control.NonFatal
import scala.NamedTuple.withNames

import cats.syntax.all.*
import cats.InvariantSemigroupal

import org.typelevel.twiddles.TwiddleSyntax

import ldbc.dsl.util.Mirrors

import ldbc.free.ResultSetIO

/**
 * Symmetric encoder and decoder of MySQL data to and from Scala types.
 *
 * @tparam A
 *   Types handled in Scala
 */
trait Codec[A] extends Encoder[A], Decoder[A]:
  self =>

  /** Forget this value is a `Codec` and treat it as an `Encoder`. */
  def asEncoder: Encoder[A] = this

  /** Forget this value is a `Codec` and treat it as a `Decoder`. */
  def asDecoder: Decoder[A] = this

  /** `Codec` is semigroupal: a pair of codecs make a codec for a pair. */
  def product[B](fb: Codec[B]): Codec[(A, B)] = new Codec[(A, B)]:
    private val pe = self.asEncoder.product(fb.asEncoder)
    private val pd = self.asDecoder.product(fb.asDecoder)

    override def offset:                Int             = self.offset + fb.offset
    override def encode(value: (A, B)): Encoder.Encoded = pe.encode(value)
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, (A, B)]] =
      pd.decode(index, statement)

  /** Contramap inputs from, and map outputs to, a new type `B`, yielding a `Codec[B]`. */
  def imap[B](f: A => B)(g: B => A): Codec[B] = new Codec[B]:
    override def offset:                                Int                                   = self.offset
    override def encode(value: B):                      Encoder.Encoded                       = self.encode(g(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, B]] =
      self.decode(index, statement).map(_.map(f))

  /** Contramap inputs from, and map decoded results to a new type `B` or an error, yielding a `Codec[B]`. */
  def eimap[B](f: A => Either[String, B])(g: B => A): Codec[B] = new Codec[B]:
    override def offset:                                Int                                   = self.offset
    override def encode(value: B):                      Encoder.Encoded                       = self.encode(g(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, B]] =
      self.decode(index, statement).map(_.flatMap(f(_).leftMap(Decoder.Error(offset, _))))

  /** Lift this `Codec` into `Option`, where `None` is mapped to and from a vector of `NULL`. */
  override def opt: Codec[Option[A]] = new Codec[Option[A]]:
    override def offset:                   Int             = self.offset
    override def encode(value: Option[A]): Encoder.Encoded =
      value.fold(Encoder.Encoded.success(List(None)))(self.encode)
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Option[A]]] =
      for
        value   <- self.decode(index, statement)
        wasNull <- ResultSetIO.wasNull()
      yield if wasNull then Right(None) else value.map(Some(_))

object Codec extends TwiddleSyntax[Codec]:

  def apply[A](using codec: Codec[A]): Codec[A] = codec

  def derived[P <: Product](using mirror: Mirror.ProductOf[P], codec: Codec[mirror.MirroredElemTypes]): Codec[P] =
    codec.to[P]

  /**
   * A codec for a value stored as a JSON document, such as in a JSON column. The value is written as the JSON text
   * returned by `encode`, and read by passing the JSON text of the column to `decode`. Any JSON library can be used.
   *
   * {{{
   *   import io.circe.*, io.circe.parser.decode, io.circe.syntax.*
   *
   *   case class Settings(theme: String) derives io.circe.Codec
   *
   *   given Codec.Json[Settings] =
   *     Codec.json[Settings](_.asJson.noSpaces, text => decode[Settings](text).left.map(_.getMessage))
   * }}}
   *
   * Give the codec as a `Codec.Json`, as above, so that the query builders know the value is stored as JSON and give
   * its columns the JSON functions, such as `extract`.
   *
   * A document that `decode` rejects, and an exception that `encode` or `decode` throws, are reported as a failure of
   * the codec, without the document. `decode` is not called for `NULL`, which is `None` for `Option[A]`.
   *
   * @param encode
   *   Writes a value as a JSON text.
   * @param decode
   *   Reads a value from a JSON text, or returns why the text is not a value.
   */
  def json[A](encode: A => String, decode: String => Either[String, A]): Codec.Json[A] =
    val write = encode
    val read  = decode
    new Codec.Json[A]:
      override def offset: Int = 1

      override def encode(value: A): Encoder.Encoded =
        try Encoder.Encoded.success(List(write(value)))
        catch
          case NonFatal(error) =>
            Encoder.Encoded.failure(s"Could not encode the value as a JSON document: ${ error.getMessage }")

      override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, A]] =
        Codec[String]
          .decode(index, statement)
          .map(_.flatMap { text =>
            val decoded =
              try read(text)
              catch case NonFatal(error) => Left(error.getMessage)
            decoded.leftMap(message => Decoder.Error(offset, s"Could not decode the JSON document: $message"))
          })

  /** A codec of a value stored as a JSON document, made with [[Codec.json]]. */
  @implicitNotFound(
    "${A} has no Codec.Json, so it cannot be stored as a JSON document. Give its codec as a Codec.Json, made with Codec.json."
  )
  trait Json[A] extends Codec[A]

  inline def derivedEnum[E <: Enum](using mirror: Mirror.SumOf[E]): Codec[E] =
    Codec[String].eimap { name =>
      Mirrors.summonLabels[mirror.MirroredElemLabels].indexOf(name) match
        case -1 => Left(s"${ constValue[mirror.MirroredLabel] } Enum value $name not found")
        case i  => Right(Mirrors.summonEnumCases[mirror.MirroredElemTypes, E](constValue[mirror.MirroredLabel])(i))
    } { `enum` =>
      val labels = Mirrors.summonLabels[mirror.MirroredElemLabels]
      labels(mirror.ordinal(`enum`))
    }

  private def readCatchError[A](offset: Int, func: => ResultSetIO[A]): ResultSetIO[Either[Decoder.Error, A]] =
    func.map { value =>
      Option(value) match
        case Some(result) => Right(result)
        case None         => Left(Decoder.Error(offset, "Result is null", None))
    }

  given InvariantSemigroupal[Codec] with
    override def imap[A, B](fa:    Codec[A])(f:  A => B)(g: B => A): Codec[B]      = fa.imap(f)(g)
    override def product[A, B](fa: Codec[A], fb: Codec[B]):          Codec[(A, B)] = fa.product(fb)

  given Codec[Boolean] with
    override def offset:                 Int             = 1
    override def encode(value: Boolean): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Boolean]] =
      readCatchError(offset, ResultSetIO.getBoolean(index))

  given Codec[Byte] with
    override def offset:              Int             = 1
    override def encode(value: Byte): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Byte]] =
      readCatchError(offset, ResultSetIO.getByte(index))

  given Codec[Short] with
    override def offset:               Int             = 1
    override def encode(value: Short): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Short]] =
      readCatchError(offset, ResultSetIO.getShort(index))

  given Codec[Int] with
    override def offset:             Int             = 1
    override def encode(value: Int): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Int]] =
      readCatchError(offset, ResultSetIO.getInt(index))

  given Codec[Long] with
    override def offset:              Int             = 1
    override def encode(value: Long): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Long]] =
      readCatchError(offset, ResultSetIO.getLong(index))

  given Codec[Float] with
    override def offset:               Int             = 1
    override def encode(value: Float): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Float]] =
      readCatchError(offset, ResultSetIO.getFloat(index))

  given Codec[Double] with
    override def offset:                Int             = 1
    override def encode(value: Double): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Double]] =
      readCatchError(offset, ResultSetIO.getDouble(index))

  given Codec[BigDecimal] with
    override def offset:                    Int             = 1
    override def encode(value: BigDecimal): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, BigDecimal]] =
      readCatchError(offset, ResultSetIO.getBigDecimal(index))

  given Codec[String] with
    override def offset:                Int             = 1
    override def encode(value: String): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, String]] =
      readCatchError(offset, ResultSetIO.getString(index))

  given Codec[Array[Byte]] with
    override def offset:                     Int             = 1
    override def encode(value: Array[Byte]): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Array[Byte]]] =
      readCatchError(offset, ResultSetIO.getBytes(index))

  given codecArrayFloat: Codec[Array[Float]] with
    override def offset:                      Int             = 1
    override def encode(value: Array[Float]): Encoder.Encoded =
      Encoder.Encoded.success(List(value.mkString("[", ",", "]")))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Array[Float]]] =
      readCatchError(
        offset,
        ResultSetIO.getBytes(index).map { bytes =>
          if bytes == null || bytes.isEmpty then Array.empty[Float]
          else
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            Array.fill(bytes.length / 4)(buffer.getFloat())
        }
      )

  given Codec[LocalTime] with
    override def offset:                   Int             = 1
    override def encode(value: LocalTime): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, LocalTime]] =
      readCatchError(offset, ResultSetIO.getTime(index))

  given Codec[LocalDate] with
    override def offset:                   Int             = 1
    override def encode(value: LocalDate): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, LocalDate]] =
      readCatchError(offset, ResultSetIO.getDate(index))

  given Codec[LocalDateTime] with
    override def offset:                       Int             = 1
    override def encode(value: LocalDateTime): Encoder.Encoded = Encoder.Encoded.success(List(value))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, LocalDateTime]] =
      readCatchError(offset, ResultSetIO.getTimestamp(index))

  given [A](using codec: Codec[Int]): Codec[Year] =
    codec.imap(Year.of)(_.getValue)

  given [A](using codec: Codec[String]): Codec[YearMonth] =
    codec.imap(YearMonth.parse)(_.toString)

  given [A](using codec: Codec[String]): Codec[BigInt] =
    codec.imap(str => if str == null then null else BigInt(str))(_.toString)

  given Codec[None.type] with
    override def offset:                   Int             = 1
    override def encode(value: None.type): Encoder.Encoded = Encoder.Encoded.success(List(None))
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, None.type]] =
      ResultSetIO.pure(Right(None))

  given [A](using codec: Codec[A]): Codec[Option[A]] = codec.opt

  given [A, B](using ca: Codec[A], cb: Codec[B]): Codec[(A, B)] = ca.product(cb)

  /** Reads and writes a named tuple as its values, in order. */
  given [N <: Tuple, V <: Tuple](using codec: Codec[V]): Codec[NamedTuple.NamedTuple[N, V]] =
    codec.imap(_.withNames[N])(_.toTuple)

  given [H, T <: Tuple](using dh: Codec[H], dt: Codec[T]): Codec[H *: T] =
    dh.product(dt).imap { case (h, t) => h *: t }(tuple => (tuple.head, tuple.tail))

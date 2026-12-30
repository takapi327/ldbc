/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl

import cats.data.NonEmptyList

import ldbc.dsl.codec.Decoder
import ldbc.dsl.util.FactoryCompat

/**
 * Trait for determining what type of search system statements are retrieved from the database.
 *
 * @tparam T
 *   Column Tuples
 */
trait Query[T]:

  /**
   * Functions for safely retrieving data from a database in an array or Option type.
   */
  def to[G[_]](using FactoryCompat[T, G[T]], CallSite): DBIO[G[T]]

  /**
   * A method to return the data to be retrieved from the database as is. If the data does not exist, an exception is
   * raised. Use the [[to]] method if you want to retrieve individual data.
   */
  def unsafe(using CallSite): DBIO[T]

  /**
   * A method to return the data to be retrieved from the database as an Option type. If the data does not exist, None
   * is returned.
   * If there is more than one row to be returned, an exception is raised.
   */
  def option(using CallSite): DBIO[Option[T]]

  /**
   * A method to return the data to be retrieved from the database as a NonEmptyList type.
   * If there is no data, an exception is raised.
   */
  def nel(using CallSite): DBIO[NonEmptyList[T]]

object Query:

  private[ldbc] case class Impl[T](
    statement: String,
    params:    List[Parameter.Dynamic],
    decoder:   Decoder[T]
  ) extends Query[T]:

    override def to[G[_]](using factory: FactoryCompat[T, G[T]], site: CallSite): DBIO[G[T]] =
      DBIO.traced("to", DBIO.queryTo(statement, params, decoder, factory))

    override def unsafe(using CallSite): DBIO[T] =
      DBIO.traced("unsafe", DBIO.queryA(statement, params, decoder))

    override def option(using CallSite): DBIO[Option[T]] =
      DBIO.traced("option", DBIO.queryOption(statement, params, decoder))

    override def nel(using CallSite): DBIO[NonEmptyList[T]] =
      DBIO.traced("nel", DBIO.queryNel(statement, params, decoder))

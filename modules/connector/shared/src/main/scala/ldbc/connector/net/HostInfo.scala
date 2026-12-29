/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.net

case class HostInfo(
  host:     String,
  port:     Int,
  user:     String,
  password: Option[String],
  database: Option[String]
):

  val url: String = s"jdbc:mysql://$host:$port" + database.map("/" + _).getOrElse("")

  /**
   * Shows where and as whom the connection is made, with the password masked, as MySQL Connector/J's `HostInfo` leaves
   * it out. Host information is held by the connection and its protocol, so whatever prints either of them prints this.
   */
  override def toString: String =
    s"HostInfo(host=$host, port=$port, user=$user, password=${ password.fold("None")(_ => "***") }, database=$database)"

/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql.net.packet.response

import munit.FunSuite

import ldbc.mysql.net.packet.response.InitialPacket.Vendor
import ldbc.mysql.util.Version

class InitialPacketVersionTest extends FunSuite:

  test("MariaDB 10 strips the 5.5.5- prefix and is compared as MySQL 5.7") {
    assertEquals(
      InitialPacket.parseServerVersion("5.5.5-10.11.20-MariaDB-ubu2204"),
      (Vendor.MariaDB, Version(5, 7, 0), Version(10, 11, 20))
    )
  }

  test("MariaDB 11 has no prefix and is compared as MySQL 5.7") {
    assertEquals(
      InitialPacket.parseServerVersion("11.4.9-MariaDB-ubu2404"),
      (Vendor.MariaDB, Version(5, 7, 0), Version(11, 4, 9))
    )
  }

  test("MySQL is compared as the version it reports, including calendar versions") {
    assertEquals(InitialPacket.parseServerVersion("8.4.7"), (Vendor.MySQL, Version(8, 4, 7), Version(8, 4, 7)))
    assertEquals(InitialPacket.parseServerVersion("26.10.0.1"), (Vendor.MySQL, Version(26, 10, 0), Version(26, 10, 0)))
  }

  test("a version that cannot be read is treated as MySQL 0.0.0, as before") {
    assertEquals(InitialPacket.parseServerVersion("unknown"), (Vendor.MySQL, Version(0, 0, 0), Version(0, 0, 0)))
  }

/**
 *  This file is part of the ldbc.
 *  For the full copyright and license information,
 *  please view the LICENSE file that was distributed with this source code.
 */

import sbt.*

import laika.ast.Path.Root
import laika.config.{ Version, Versions }
import laika.helium.config.*

import org.typelevel.sbt.TypelevelSitePlugin.autoImport.*

object LaikaSettings {

  object versions {

    private val archive: Boolean = sys.env.get("LDBC_DOCS_ARCHIVE").contains("true")

    private def version(version: String, label: String = "EOL"): Version = {
      val (pathSegment, canonical) = version match {
        case LdbcVersions.latest if !archive => ("latest", true)
        case _                               => (version, false)
      }

      val v =
        Version(version, pathSegment)
          .withFallbackLink("/index.html")
          .withLabel(label)
      if (canonical) v.setCanonical else v
    }

    val v02:     Version      = version(LdbcVersions.v02)
    val v03:     Version      = version(LdbcVersions.v03)
    val v04:     Version      = version(LdbcVersions.v04)
    val v05:     Version      = version(LdbcVersions.v05)
    val v06:     Version      = version(LdbcVersions.v06)
    val v07:     Version      = version(LdbcVersions.v07)
    val v08:     Version      = version(LdbcVersions.v08)
    val v09:     Version      = version(LdbcVersions.v09)
    val v010:    Version      = version(LdbcVersions.latest, "Stable")
    val current: Version      = v010
    val all:     Seq[Version] = Seq(v010, v09, v08, v07, v06, v05, v04, v03, v02)

    val config: Versions = Versions
      .forCurrentVersion(current)
      .withOlderVersions(all.dropWhile(_ != current).drop(1) *)
      .withNewerVersions(all.takeWhile(_ != current) *)
  }

  private object paths {
    val apiLink = "https://javadoc.io/doc/io.github.takapi327/ldbc-dsl_3/latest/index.html"
  }

  val helium = Def.setting(
    tlSiteHelium.value.site
      .internalCSS(Root / "css" / "site.css")
      .site
      .topNavigationBar(
        navLinks = Seq(
          IconLink.external(paths.apiLink, HeliumIcon.api)
        ),
        versionMenu = VersionMenu.create(
          "Version",
          "Choose Version",
          additionalLinks = Seq(TextLink.internal(Root / "older-versions.md", "Older Versions"))
        )
      )
      .site
      .versions(versions.config)
      .build
  )
}

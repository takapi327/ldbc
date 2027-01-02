/**
 *  This file is part of the ldbc.
 *  For the full copyright and license information,
 *  please view the LICENSE file that was distributed with this source code.
 */

lazy val checkGenerated = taskKey[Unit]("Checks that the plugin generated the expected sources")

lazy val root = (project in file("."))
  .settings(
    name                      := "ldbc-plugin-example",
    scalaVersion              := sys.props.get("scala.version").getOrElse("3.9.0"),
    version                   := "0.1",
    run / fork                := true,
    Compile / parseFiles      := List(baseDirectory.value / "test.sql"),
    Compile / customYamlFiles := List(
      baseDirectory.value / "custom.yml"
    ),
    checkGenerated := {
      val directory = (Compile / sourceManaged).value
      val expected  = List(
        "location/Country.scala",
        "test/SubTest.scala",
        "test/Test.scala",
        "test/Alias.scala",
        "test/JavaTime.scala"
      )
      val missing = expected.filterNot(path => (directory / path).exists)
      if (missing.nonEmpty) sys.error(s"Not generated under $directory: ${ missing.mkString(", ") }")
    }
  )
  .enablePlugins(Ldbc)

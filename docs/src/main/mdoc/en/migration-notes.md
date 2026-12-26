{%
  laika.title = Migration Notes
  laika.metadata.language = en
%}

# Migration Notes (0.8.x to 0.9.x)

0.9.x is a major change that re-architects ldbc to be effect-agnostic (tagless-final). The driver up to 0.8.x (`ldbc-connector`) was implemented on top of Cats Effect 3 (`IO`). In 0.9.x, ldbc introduces its own effect type-class hierarchy (`Async ⊂ Temporal ⊂ Concurrent`) and builds the driver, network layer, and connection pool on top of it. This lets **Cats Effect (`IO`) / ZIO (`Task`) / `scala.concurrent.Future`** each run natively. In addition, a lightweight effect type `Fx` that depends on no external effect library is also newly introduced in 0.9.x (`ldbc-fx`), used as the `Future` backend and for standalone use.

> **Important**: The existing `ldbc-connector` (the Cats Effect-based MySQL connector) and `ldbc-zio-interop` **are deprecated**. They are still published in 0.9.x so that existing code keeps working, but they will be removed in a future version. 0.9.x adds the **effect-agnostic new driver `ldbc-mysql`**, together with per-effect bridges (`ldbc-cats-effect` / `ldbc-zio` / `ldbc-future`), as their successor.
>
> However, making ldbc effect-agnostic **did introduce breaking changes in the shared modules (`ldbc-sql` / `ldbc-core` / `ldbc-dsl`)**. Even if you keep using `ldbc-connector`, code that acquires connections (`getConnection`) or requires `Sync[DBIO]` has to be updated (streaming keeps working as long as you have `import ldbc.connector.*`). See "Breaking Changes" below for details.
>
> New projects should use `ldbc-mysql` (and the bridge for their effect) rather than `ldbc-connector` / `ldbc-zio-interop`, and existing projects should plan their migration to `ldbc-mysql` before the deprecated modules are removed.

## Packages

**Existing packages (carried over from 0.8.x)**

| Module / Platform                | JVM | Scala Native | Scala.js | Scaladoc                                                                                                                                                              |
|----------------------------------|:---:|:------------:|:--------:|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `ldbc-sql`                       |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-sql_3)                       |
| `ldbc-core`                      |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-core_3)                      |
| `ldbc-connector` *(legacy)*      |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-connector_3)                 |
| `jdbc-connector`                 |  ✅  |      ❌       |    ❌     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/jdbc-connector_3)                 |
| `ldbc-dsl`                       |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-dsl_3)                       |
| `ldbc-statement`                 |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-statement_3)                 |
| `ldbc-query-builder`             |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-query-builder_3)             |
| `ldbc-schema`                    |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-schema_3)                    |
| `ldbc-codegen`                   |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-codegen_3)                   |
| `ldbc-plugin`                    |  ✅  |      ❌       |    ❌     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-plugin_2.12_1.0)             |
| `ldbc-testkit`                   |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-testkit_3)                   |
| `ldbc-testkit-munit`             |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-testkit-munit_3)             |
| `ldbc-zio-interop` *(legacy)*    |  ✅  |      ❌       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-zio-interop_3)               |
| `ldbc-authentication-plugin`     |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-authentication-plugin_3)     |
| `ldbc-aws-authentication-plugin` |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-aws-authentication-plugin_3) |

**Packages newly added in 0.9.x**

| Module / Platform            | JVM | Scala Native | Scala.js | Overview                                                                                     |
|------------------------------|:---:|:------------:|:--------:|----------------------------------------------------------------------------------------------|
| `ldbc-effect`                |  ✅  |      ✅       |    ✅     | Effect type-class hierarchy (`Async` / `Temporal` / `Concurrent`) and concurrency primitives (Ref / Deferred / Semaphore / Resource) |
| `ldbc-fx`                    |  ✅  |      ✅       |    ✅     | The lightweight effect type `Fx` introduced in 0.9.x. A `Concurrent[Fx]` instance for the `Future` backend and standalone use |
| `ldbc-net`                   |  ✅  |      ✅       |    ✅     | Effect-agnostic non-blocking transport (IoEngine + `Socket[F]`)                              |
| `ldbc-pool`                  |  ✅  |      ✅       |    ✅     | Effect-agnostic connection pool (`F: Concurrent`)                                            |
| `ldbc-mysql`                 |  ✅  |      ✅       |    ✅     | **Effect-agnostic MySQL driver** (Cats Effect-free; the successor to `ldbc-connector`)       |
| `ldbc-telemetry`             |  ✅  |      ✅       |    ✅     | DB-agnostic OpenTelemetry tracing / metrics SPI (Tracer / Span / Meter)                      |
| `ldbc-otel4s`                |  ✅  |      ✅       |    ✅     | otel4s backend implementation of the `ldbc-telemetry` SPI (for Cats Effect)                  |
| `ldbc-zio-telemetry`         |  ✅  |      ❌       |    ❌     | zio-telemetry backend implementation of the `ldbc-telemetry` SPI (JVM only)                  |
| `ldbc-cats-effect`           |  ✅  |      ✅       |    ✅     | Cats Effect (`IO`) bridge. fs2 streaming and `Connector[IO]`                                 |
| `ldbc-future`                |  ✅  |      ✅       |    ✅     | `scala.concurrent.Future` bridge (uses `Fx` as the backend internally)                       |
| `ldbc-zio`                   |  ✅  |      ✅       |    ✅     | ZIO (`Task`) bridge. ZStream streaming and `Connector[Task]`                                 |

## 🎯 Key Changes

### 1. Effect-agnostic (tagless-final)

This is the central change in 0.9.x. The driver up to 0.8.x (`ldbc-connector`) was implemented assuming Cats Effect 3 (`IO`). In 0.9.x, ldbc introduces its own effect type-class hierarchy and builds the driver, network layer, and pool on top of it.

```
Async ⊂ Temporal ⊂ Concurrent   (ldbc-effect)
```

- **Effects that have `Concurrent` run natively**: a `Concurrent[F]` instance is provided for each of `IO` / `Task` / `Fx`, and they run without any inter-effect conversion or bridge layer.
- **`Future` cannot satisfy `Concurrent`**, so it uses `Fx` as the backend internally and converts the result to `Future` exactly once (`ldbc-future`).
- Cats Effect independence is achieved. The driver core (`ldbc-mysql` / `ldbc-net` / `ldbc-pool`) references only the `ldbc.effect` type classes and does not depend on cats-effect.

From a user's perspective, the main difference is that **the module you depend on and how you obtain a `Connector` change depending on which effect you use**.

### 2. New connector layout (per-effect bridges)

The effect-agnostic driver `ldbc-mysql` is not tied to a specific effect on its own. The `Connector[F]` that actually runs queries is obtained from the bridge module corresponding to the effect you use.

| Effect                    | Modules                                 | Where to obtain `Connector`          |
|---------------------------|-----------------------------------------|--------------------------------------|
| Cats Effect (`IO`)        | `ldbc-mysql` + `ldbc-cats-effect`       | `ldbc.catseffect.Connector`          |
| ZIO (`Task`)              | `ldbc-mysql` + `ldbc-zio`               | `ldbc.zio.Connector`                 |
| `scala.concurrent.Future` | `ldbc-mysql` + `ldbc-future`            | `ldbc.future.Connector`              |

Every bridge provides the same `fromConnection` / `fromDataSource` as `ldbc-connector` (`fromConfig` is provided on each `MySQLDataSource`). The return type is always the common base type `ldbc.Connector[F]`.

**Cats Effect (`IO`) example:**

```scala mdoc:silent:nest
import cats.effect.IO

import ldbc.dsl.*
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }

val datasource = MySQLDataSource
  .build[IO]("127.0.0.1", 3306, "user")
  .setPassword("password")
  .setDatabase("world")
  .setSSL(SSL.Trusted)

val connector = Connector.fromDataSource(datasource)

sql"SELECT name FROM city LIMIT 1".query[String].to[Option].readOnly(connector)
```

**ZIO (`Task`) example:**

```scala mdoc:silent:nest
import zio.Task

import ldbc.dsl.*
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.zio.Connector
import ldbc.zio.given

val datasource = MySQLDataSource
  .build[Task]("127.0.0.1", 3306, "user")
  .setPassword("password")
  .setDatabase("world")
  .setSSL(SSL.Trusted)

val connector = Connector.fromDataSource(datasource)
```

> **If you do not migrate from `ldbc-connector`**: you can keep using `import ldbc.connector.*` with `MySQLDataSource` / `Connector.fromDataSource` as before. The query-building side APIs such as the DSL (`ldbc-dsl`) and schema (`ldbc-schema`) are shared, so you can switch between the two just by swapping the `Connector[F]`.

### 3. Streaming is native per effect

Query-result streaming is provided with each effect's native stream type.

- Cats Effect (`IO`): `fs2.Stream` (`ldbc-cats-effect`)
- ZIO (`Task`): `zio.stream.ZStream` (`ldbc-zio`)

As part of this, `ldbc-dsl` dropped its fs2 dependency and `Query#stream` was removed from it. **If you keep using `ldbc-connector`, `query.stream` keeps working as long as you have `import ldbc.connector.*`** — `ldbc-connector` depends on `ldbc-cats-effect` and re-exports `stream`. Only `ldbc-mysql` users need to add `ldbc-cats-effect`. See item 2 under "Breaking Changes" for details.

### 4. Telemetry backends are separated

The tracing / metrics SPI is extracted into the DB-agnostic `ldbc-telemetry`, and the actual backends are separate modules.

- `ldbc-otel4s`: otel4s backend (for Cats Effect; spans run natively on the effect `F`, so there is no round-trip overhead)
- `ldbc-zio-telemetry`: zio-telemetry backend (JVM only)

By default it is a no-op (emits nothing); you add the corresponding backend module only when you use telemetry. Telemetry for `ldbc-connector` (otel4s-based) is unchanged.

## Breaking Changes

0.9.x is a release that adds new modules, but making ldbc effect-agnostic **did introduce breaking changes in the shared modules (`ldbc-sql` / `ldbc-core` / `ldbc-dsl`)**. Even if you keep using `ldbc-connector` / `jdbc-connector` as-is, any code matching the items below has to be updated.

On the other hand, **the query-building APIs are the same as in 0.8.x**: the `sql"..."` interpolator, `query` / `to[List]` / `unsafe` / `option` / `nel`, `readOnly` / `commit` / `transaction` / `rollback`, the query builder (`ldbc-query-builder`), schema definitions (`ldbc-schema`), and code generation (`ldbc-codegen`) are unchanged.

| # | Change | Affects |
|---|--------|---------|
| 1 | `DataSource` moved, and `getConnection`'s return type changed | Code calling `getConnection` directly / custom `DataSource` implementations |
| 2 | `Query#stream` moved to `ldbc-cats-effect` | Code using fs2 streaming (no impact when using `ldbc-connector`) |
| 3 | `Sync[DBIO]` became `MonadError[DBIO, Throwable]` | Code requiring `Sync` for `DBIO` |
| 4 | cats-effect-derived operations removed from the Free algebra | Code implementing its own interpreter (`Visitor`) |
| 5 | Transitive dependency changes | Code relying on fs2 / cats-effect coming in via `ldbc-dsl` / `ldbc-core` |
| 6 | A connection closed mid-read is reported as `EofException` | Code catching `SQLTimeoutException` to detect a closed connection (`ldbc-mysql`) |
| 7 | Server-sent `08xxx` errors are no longer transient | Code catching `SQLTransientConnectionException` for errors the server reports (`ldbc-mysql`) |
| 8 | `execute` reports whether the first result is a result set | Code relying on `execute()` returning whether rows were found |
| 9 | Failed writes are reported on Scala.js | Scala.js code that relied on a failed write looking successful (`ldbc-net`) |
| 10 | `ldbc-testkit` works with any `DataSource` and effect | Code calling `RollbackHandler` directly / builds relying on `ldbc-testkit` bringing in `ldbc-connector` |

### 1. `DataSource` moved to `ldbc.sql`, and `getConnection`'s return type changed

| | 0.8.x | 0.9.0 |
|---|---|---|
| Type | `ldbc.DataSource` | `ldbc.sql.DataSource` |
| `getConnection` | `Resource[F, Connection[F]]` | `F[(Connection[F], F[Unit])]` (allocated form) |

`ldbc.DataSource` was removed and is now `ldbc.sql.DataSource`. If you use `import ldbc.connector.*` / `import jdbc.connector.*`, the type name still resolves because each package object re-exports `ldbc.sql.DataSource`. If you wrote `import ldbc.DataSource` directly, the import has to change.

`getConnection` now returns **the connection together with its release action** rather than a `Resource`. `Resource` is a different type per effect (`cats.effect.Resource` / ZIO's `Scope` / `ldbc.effect.Resource`), so putting it in the signature would pin `DataSource` to one particular effect. With the allocated form, Cats Effect / ZIO / Fx / Future can all share the same `DataSource[F]`.

**Before:**

```scala
datasource.getConnection.use { conn =>
  conn.setCatalog("world") *> conn.getCatalog()
}
```

**After (`ldbc-connector`):** import the `use` extension method. It is implemented with a bracket, so the release runs on success, error, and cancellation alike.

```scala
import ldbc.connector.syntax.*

datasource.use { conn =>
  conn.setCatalog("world") *> conn.getCatalog()
}
```

With the effect-agnostic driver (`ldbc-mysql`), `import ldbc.mysql.syntax.*` (or `import ldbc.pool.*`) brings in an equivalent `use`.

**If you want a `Resource`**, or if you use `jdbc-connector` alone and therefore cannot reach `ldbc.connector.syntax`, build it yourself:

```scala
val connection: Resource[F, Connection[F]] =
  Resource.make(datasource.getConnection)(_._2).map(_._1)
```

**If you implement your own `DataSource`**, update the `getConnection` implementation. An existing `Resource`-based implementation migrates by appending `.allocated`.

```scala
// Before
override def getConnection: Resource[F, Connection[F]] =
  Resource.fromAutoCloseable(...).map(ConnectionImpl(_))

// After
override def getConnection: F[(Connection[F], F[Unit])] =
  Resource.fromAutoCloseable(...).map(ConnectionImpl(_)).allocated
```

### 2. `Query#stream` moved from `ldbc-dsl` to `ldbc-cats-effect`

`ldbc-dsl` dropped its fs2 dependency and removed `stream` / `stream(fetchSize)` from `Query`. fs2 streaming is now provided as an extension method in `ldbc-cats-effect`. **What you have to do depends on which driver you use.**

#### Using `ldbc-connector` (the existing driver)

**No dependency to add.** `ldbc-connector` depends on `ldbc-cats-effect`, and the `ldbc.connector` package object re-exports `stream` and `syncDBIO`, so `query.stream` keeps working as long as you have `import ldbc.connector.*`.

```scala
import ldbc.dsl.*
import ldbc.connector.*

sql"SELECT name FROM city".query[String].stream(100)
```

Only if you referred to the package in qualified form (`ldbc.connector.MySQLDataSource`) rather than importing it with a wildcard do you need to add `import ldbc.connector.*` — in 0.8.x, `stream` came in from `import ldbc.dsl.*`.

@:callout(warning)

When you use `ldbc-connector`, **you cannot import both `ldbc.connector.*` and `ldbc.catseffect.*` in the same file**. `stream`, `syncDBIO` and `Connector` all come in from both and every one of them becomes ambiguous. Stick to one of the two, or import only the names you need.

@:@

#### Using `ldbc-mysql` (the effect-agnostic driver)

You need to add `ldbc-cats-effect` and `import ldbc.catseffect.{ *, given }`. The `given` brings in the `Concurrent[IO]` instance the driver runs on; Scala 3 does not include givens in a wildcard import.

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-cats-effect" % "0.9.0"
```

**Before:**

```scala
import ldbc.dsl.*

sql"SELECT name FROM city".query[String].stream(100)
```

**After:**

```scala mdoc:compile-only
import ldbc.dsl.*
import ldbc.catseffect.{ *, given }

sql"SELECT name FROM city".query[String].stream(100)
```

To use `ZStream` with ZIO, add `ldbc-zio` and call `query.stream(connector)`. (`ZStream` is always a ZIO type, so it cannot be built on top of `DBIO`; it takes the connector as an argument instead.)

### 3. `Sync[DBIO]` became `MonadError[DBIO, Throwable]`

`ldbc-dsl` dropped its cats-effect dependency and changed the instance it provides for `DBIO`. The instance brought implicitly into scope by `import ldbc.dsl.*` changes accordingly.

| | 0.8.x | 0.9.0 |
|---|---|---|
| Provided by `import ldbc.dsl.*` | `implicit val syncDBIO: Sync[DBIO]` | `implicit val monadErrorDBIO: MonadError[DBIO, Throwable]` |
| When you need `Sync[DBIO]` | `ldbc.dsl.DBIO.syncDBIO` | `ldbc.catseffect.syncDBIO` (`ldbc-cats-effect`) |

If you only use cats error-handling combinators such as `raiseError` / `handleErrorWith` / `attempt` / `onError` on `DBIO`, no change is needed. Where `Sync[DBIO]` is explicitly required (for example when combining with fs2), add `import ldbc.catseffect.*`.

Note that `ldbc.catseffect.syncDBIO` has `rootCancelScope = Uncancelable`. `DBIO` is a Free program and cannot express real cancellation, so `MonadCancel` operations behave as their uncancelable identities.

### 4. cats-effect-derived operations removed from `DBIO` / the Free algebra

The following were removed from `ConnectionOp` / `StatementOp` / `PreparedStatementOp`:

- `Monotonic` / `Realtime` (and constructors such as `ConnectionIO.monotonic` / `realtime`)
- `ForceR` / `Uncancelable` / `Poll1` / `Canceled` / `OnCancel` (and `capturePoll`)
- the `given Sync[PreparedStatementIO]` on `PreparedStatementIO`
- `Suspend(hint: Sync.Type, thunk)`. Only `ConnectionOp` keeps a `Suspend(thunk)` that takes no `Sync.Type`; it was removed from `StatementOp` / `PreparedStatementOp`

In addition, `drainRows` was added to `ResultSetOp.Visitor` (an operation that decodes a fully materialized result set in a single effect).

`KleisliInterpreter`'s constraint was relaxed from `Sync[F]` to `MonadError[F, Throwable]`. Since `Sync[F]` satisfies `MonadError[F, Throwable]`, callers of `KleisliInterpreter` need no change.

**Impact**: code that calls `ConnectionIO.monotonic` and friends directly, and code that implements `ConnectionOp.Visitor` / `StatementOp.Visitor` / `PreparedStatementOp.Visitor` / `ResultSetOp.Visitor` itself (i.e. a custom interpreter), will fail to compile. Ordinary DSL usage is unaffected.

### 5. Transitive dependency changes

| Module | 0.8.x | 0.9.0 |
|--------|-------|-------|
| `ldbc-core` | `cats-free` + `cats-effect` | `cats-free` only |
| `ldbc-dsl` | `twiddles-core` + `fs2-core` | `twiddles-core` only |

If you relied on cats-effect or fs2 reaching your classpath via `ldbc-dsl` / `ldbc-core`, add those dependencies explicitly, or add `ldbc-cats-effect`. `ldbc-connector` still depends on cats-effect / fs2, and in 0.9.x it additionally depends on `ldbc-cats-effect`, so nothing is missing from your classpath if you use `ldbc-connector`.

### 6. A connection closed mid-read is reported as `EofException`

When the server closes the connection before a whole packet has been read, `ldbc-mysql` raises `ldbc.mysql.exception.EofException` (a `ldbc.sql.SQLException`), so that it can be told apart from a timeout. `ldbc-connector` reported the same situation as `SQLTimeoutException`. Code that caught `SQLTimeoutException` to detect a closed connection should catch `EofException` (or `SQLException`) instead.

### 7. Server-sent `08xxx` errors are no longer transient

Errors the server sends with an SQLSTATE of class `08` (connection exception) are now `SQLNonTransientConnectionException`, as in JDBC and MySQL Connector/J; `08000` used to be `SQLTransientConnectionException`. Failures of the connection detected on the client side, such as a broken socket, are still `SQLTransientConnectionException`, so "may succeed on retry with another connection" stays on the transient side.

### 8. `execute` reports whether the first result is a result set

`Statement.execute(sql)` and `PreparedStatement.execute()` now return `true` exactly when the first result is a result set, as JDBC defines it. They used to return whether the result set had any rows, and chose how to read the reply from the first word of the SQL, so a `CALL` was read as an update. The kind of result is now taken from the server's reply, in both `ldbc-mysql` and `ldbc-connector`.

### 9. Failed writes are reported on Scala.js

On Scala.js, a write that Node.js reported as failed used to be treated as successful. `ldbc-net` now raises the error, so the failure surfaces at the write instead of at a later read.

### 10. `ldbc-testkit` works with any `DataSource` and effect

`ldbc-testkit` and `ldbc-testkit-munit` no longer depend on `ldbc-connector`. They take any `ldbc.sql.DataSource[F]`, so they test both `ldbc-mysql` and `ldbc-connector`, with any effect that has an `ldbc.effect.Async` instance.

- **Add the driver yourself.** `ldbc-testkit` used to bring in `ldbc-connector`. Add `ldbc-mysql` (or `ldbc-connector`) to the test dependencies.
- **`LdbcSuite#dataSource` is a `DataSource[IO]`.** Overriding it with a `MySQLDataSource[IO, Unit]` of either driver still compiles.
- **`RollbackHandler.resource` returns an `ldbc.effect.Resource`** instead of a `cats.effect.Resource`, and requires an `ldbc.effect.Async[F]` instance (for `IO`, `import ldbc.catseffect.given`). Call `.use` on it as before, or convert it with `ldbc.catseffect.toIOResource`. An effect other than `IO`, `Task` or `Fx` (an arbitrary `F[_]: cats.effect.Async`) is no longer supported.
- **For effects other than `IO`**, extend the new `LdbcFunSuite[F]` and implement `unsafeToFuture`, which tells MUnit how to run an `F` value. `RollbackHandler.connection` gives the rolled-back connection itself, for building the connector of a bridge such as `ldbc.future.Connector.fromConnection`.

### `ldbc-mysql`'s `Parameter` is a new implementation for the effect-agnostic driver

`ldbc.mysql.data.Parameter` follows the same design as `ldbc-connector`'s `Parameter` (which became a `sealed trait` with `sql` removed in 0.8.0). Turning a string into a SQL literal is done only through `ldbc.mysql.data.QueryRenderer`, and `Parameter` itself only exposes a sql_mode-independent `toString` (for diagnostics). This is an internal API of the new `ldbc-mysql` module and does not affect typical user code.

### Dependencies

When using the `ldbc-mysql` effect bridges, the following are additionally required.

| Effect | Main additional dependencies |
|--------|------------------------------|
| Cats Effect | `cats-effect` / `fs2` (brought in transitively by `ldbc-cats-effect`) |
| ZIO | `zio` / `zio-streams` (brought in transitively by `ldbc-zio`) |

### Unchanged

| | 0.8.x | 0.9.0 |
|---|---|---|
| Java versions | 17, 21, 25 | unchanged |
| Scala versions | 3.3.x / 3.8.x | 3.3.x / 3.9.x |

## Behaviour Changes and New Settings

These do not require code changes, but they change what you observe or add settings.

**Connections**

- **Login timeout**: `MySQLConfig` / `MySQLDataSource` / `Connection` gain `loginTimeout` (`setLoginTimeout`), which bounds the handshake once the TCP connection is established (the server's greeting, TLS and authentication). As in MySQL Connector/J there is no limit by default. `readTimeout` now also bounds waiting for the greeting. `ldbc-connector` has the same setting.
- **`DataSource#withLoginTimeout`**: the `ldbc.sql.DataSource` SPI gains `withLoginTimeout`, next to `withConnectTimeout`. A pool calls it so that a connection attempt it has given up on still ends; implementations that cannot bound the handshake keep the default, which returns the data source unchanged.
- **Older servers and proxies**: the client now requests only the capabilities the server announces, so servers or proxies without `CLIENT_DEPRECATE_EOF` (MySQL before 5.7.5) or `CLIENT_QUERY_ATTRIBUTES` (MySQL before 8.0.23) are read correctly, including server-side prepared statements.

**Statements and results**

- **Multiple results**: results after the first one, such as the result sets of a `CALL`, are kept and handed out through `getMoreResults` / `getResultSet` / `getUpdateCount`, as in MySQL Connector/J. A `CallableStatement` no longer returns its first result set twice.
- **`CallableStatement` batches**: `addBatch` / `executeBatch` now work for `CALL`. As in Connector/J, a batch is refused when output parameters are registered.
- **Metadata**: `supportsResultSetConcurrency` answers `false` for `CONCUR_UPDATABLE`, since updatable result sets are not implemented. `getColumnDisplaySize` / `getPrecision` now report the column length (they used to report a fixed field of the protocol), and column flags such as `AUTO_INCREMENT` are read in full.

**Cats Effect imports**

- With `ldbc-mysql`, write `import ldbc.catseffect.{ *, given }`: the `Concurrent[IO]` instance the driver runs on is a `given`, which a wildcard import does not bring in.

**Connection pool**

- See [Connection Pooling](reference/Pooling.md) for how `connectionTimeout` now also bounds establishing a connection, the new `PoolStatus.creating`, retries within the acquisition window, and the circuit breaker counting consecutive failures.

## Migration Guide

### Keep using `ldbc-connector`

`ldbc-connector`'s `MySQLDataSource` / `Connector` / pooling APIs are the same as in 0.8.x. Start by bumping the version.

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-dsl"       % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-connector" % "0.9.0"
```

Then update the places matching these three items from "Breaking Changes". For most projects this completes the migration.

1. `datasource.getConnection.use { ... }` → add `import ldbc.connector.syntax.*` and use `datasource.use { ... }`
2. Using `query.stream` → with `ldbc-connector`, nothing to do as long as you have `import ldbc.connector.*`. With `ldbc-mysql`, add `ldbc-cats-effect` and `import ldbc.catseffect.*`
3. Requiring `Sync[DBIO]` → likewise `import ldbc.catseffect.*`

```scala
// If 2 or 3 applies
libraryDependencies += "io.github.takapi327" %%% "ldbc-cats-effect" % "0.9.0"
```

### Migrate to the effect-agnostic driver (`ldbc-mysql`)

Add `ldbc-mysql` and a bridge module depending on the effect you use.

**Cats Effect (`IO`):**

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-dsl"         % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-mysql"       % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-cats-effect" % "0.9.0"
```

**ZIO (`Task`):**

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-dsl"   % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-mysql" % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-zio"   % "0.9.0"
```

**`scala.concurrent.Future`:**

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-dsl"    % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-mysql"  % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-future" % "0.9.0"
```

On the code side, replace `import ldbc.connector.*` with the corresponding bridge (`ldbc.catseffect.Connector` / `ldbc.zio.Connector` / `ldbc.future.Connector`) and `ldbc.mysql.MySQLDataSource`. Query building (`sql"..."` / `query` / `readOnly` / `commit`, etc.) is shared and needs no changes.

#### API mapping from `ldbc-connector`

Most of `MySQLDataSource` / `MySQLConfig` keeps the same names (`build`, `fromConfig`, `setHost` … `setUseServerPrepStmts`, `setPlugins`, `withBefore` / `withAfter`, and so on). The following differ.

**Pooling** moved out of the driver into the separate module `ldbc-pool` (`"io.github.takapi327" %%% "ldbc-pool" % "0.9.0"`). The pool settings are no longer part of `MySQLConfig`; they are fields of `ldbc.pool.ConnectionPoolConfig`, and the pool is built over a `MySQLDataSource`.

| `ldbc-connector` | `ldbc-mysql` + `ldbc-pool` |
|---|---|
| `MySQLDataSource.pooling[F](config, metricsTracker, plugins)` | `PooledDataSource.fromDataSource[F](poolConfig, MySQLDataSource.fromConfig[F](config).setPlugins(...), metricsTracker)` |
| `MySQLDataSource.poolingWithBeforeAfter[F](config, ..., before, after)` | `PooledDataSource.fromDataSourceWithBeforeAfter[F](poolConfig, dataSource, before, after)` |
| `config.setMinConnections(n)` / `setMaxConnections(n)` | `ConnectionPoolConfig(minConnections = n, maxConnections = m)` (both required) |
| `setConnectionTimeout` / `setIdleTimeout` / `setMaxLifetime` / `setValidationTimeout` | `connectionTimeout` / `idleTimeout` / `maxLifetime` / `validationTimeout` |
| `setLeakDetectionThreshold` / `setKeepaliveTime` | `leakDetectionThreshold` / `keepaliveTime` (`Option[FiniteDuration]`) |
| `setMaintenanceInterval` / `setAdaptiveSizing` / `setAdaptiveInterval` / `setAliveBypassWindow` / `setPoolName` | `maintenanceInterval` / `adaptiveSizing` / `adaptiveInterval` / `aliveBypassWindow` / `poolName` |
| `setConnectionTestQuery(query)` | The `connectionTestQuery = Some(query)` argument of `PooledDataSource.fromDataSource` |
| `setLogPoolState(true)` / `setPoolStateLogInterval(d)` | `debug = true`; the pool state is logged every `maintenanceInterval` |

`PooledDataSource.fromDataSource` returns an `ldbc.effect.Resource`. With Cats Effect, turn it into a `cats.effect.Resource` with `ldbc.catseffect.toIOResource`:

```scala
import ldbc.catseffect.{ *, given }
import ldbc.mysql.{ MySQLConfig, MySQLDataSource }
import ldbc.pool.{ ConnectionPoolConfig, PooledDataSource }

val dataSource = MySQLDataSource.fromConfig[IO](config)
val poolConfig = ConnectionPoolConfig(minConnections = 5, maxConnections = 10)

toIOResource(PooledDataSource.fromDataSource[IO](poolConfig, dataSource)).use { pool =>
  val connector = Connector.fromDataSource(pool)
  ...
}
```

See [Connection Pooling](reference/Pooling.md) for the settings themselves.

**Network settings** moved from fs2 to `ldbc-net`, so these are not source-compatible.

| `ldbc-connector` | `ldbc-mysql` |
|---|---|
| `ldbc.connector.SSL` | `ldbc.net.SSL` (`None` / `Trusted` / `System`, plus `SSL.Custom(...)`) |
| `SSL.fromKeyStoreFile` / `fromKeyStoreResource` / `fromKeyStore` / `fromSSLContext` (JVM) | The same names on `ldbc.net.SSL` (JVM only) |
| `SSL.fromSecureContext` (Scala.js) | No counterpart; use `SSL.Custom(TrustSource.FromPemCerts(...))` for a custom CA |
| `ssl.withTLSParameters(TLSParameters(...))` | No counterpart. The TLS versions can be chosen with `SSL.Custom(trust, tlsVersions = List("TLSv1.3"))` (not on Scala Native); other fs2 `TLSParameters` settings cannot be set |
| `ssl.withFallback(true)` | No counterpart. When TLS is requested and the server does not support it, the connection fails |
| `setSocketOptions(List(SocketOption.noDelay(true), ...))` (fs2 `SocketOption`) | `setSocketOptions(SocketOptions(noDelay = true, keepAlive = ..., sendBufferSize = ..., receiveBufferSize = ...))` (`ldbc.net.SocketOptions`) |
| (no TCP connect timeout) | `setConnectTimeout(d)` (new) |

The supported TLS settings differ by platform; see [Platform Support](reference/Platforms.md).

**Telemetry and logging**

| `ldbc-connector` | `ldbc-mysql` |
|---|---|
| `given TracerProvider[F]` / `given MeterProvider[F]` (otel4s) required by `pooling` | Not required. Pass the tracer and meter to the data source and the pool explicitly |
| `setTracer(tracer)` with an otel4s `Tracer` | `setTracer(tracer)` with an `ldbc.telemetry.Tracer`; from otel4s: `Otel4sTelemetry.tracerProvider(otel.tracerProvider).tracer(name).get` (`ldbc-otel4s`) |
| `Connector.fromDataSource(dataSource, Some(logHandler))` | `Connector.fromDataSource(dataSource, logHandler)` (not wrapped in `Option`) |

See [Telemetry](reference/Telemetry.md) for the details.

### Enable telemetry

**Cats Effect (otel4s):**

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-otel4s" % "0.9.0"
```

**ZIO (zio-telemetry, JVM only):**

```scala
libraryDependencies += "io.github.takapi327" %% "ldbc-zio-telemetry" % "0.9.0"
```

## Summary

0.9.x delivers the following.

1. **Effect-agnostic**: the `Async` / `Temporal` / `Concurrent` type-class hierarchy lets you handle `IO` / `Task` / `Future` / `Fx` natively
2. **Multi-effect support**: bridges for Cats Effect / ZIO / Future are added. Streaming is also provided natively via fs2 / ZStream
3. **Telemetry separation**: a DB-agnostic SPI (`ldbc-telemetry`) separated from the otel4s / zio-telemetry backends
4. **The existing driver stays usable**: `ldbc-connector` still works in 0.9.x; moving to the effect-agnostic driver is optional

That said, making ldbc effect-agnostic introduced breaking changes in the shared modules (`ldbc-sql` / `ldbc-core` / `ldbc-dsl`). Even projects that keep using `ldbc-connector` need to update the places that call `getConnection`, use `Query#stream`, or require `Sync[DBIO]`. See "Breaking Changes" below for details. The query-building APIs are unchanged, so the edits are confined to the connection-acquisition and streaming boundaries.

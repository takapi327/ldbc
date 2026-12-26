{%
laika.title = Telemetry
laika.metadata.language = en
%}

# Telemetry (Tracing and Metrics)

ldbc supports distributed tracing and metrics collection compliant with [OpenTelemetry Semantic Conventions](https://opentelemetry.io/docs/specs/semconv/db/). Internally it uses [otel4s](https://typelevel.org/otel4s/), and works on all platforms: JVM, JS, and Native.

When no OpenTelemetry backend is connected, tracing and metrics automatically become no-ops with zero performance impact.

## Dependencies

In 0.9.x, the telemetry SPI (`Tracer`/`Meter`) is defined by the DB-agnostic `ldbc-telemetry`, and its backend is plugged in via a separate module. When using otel4s with Cats Effect (`IO`), add `ldbc-otel4s` (`ldbc-telemetry` is introduced transitively by `ldbc-mysql`). To actually collect and export telemetry data, additionally add an OpenTelemetry SDK backend.

```scala mdoc:invisible
import cats.effect.IO
import ldbc.mysql.MySQLDataSource
import ldbc.catseffect.{ *, given }
import ldbc.otel4s.Otel4sTelemetry

def otel: org.typelevel.otel4s.oteljava.OtelJava[IO] = ???
def tracer: ldbc.telemetry.Tracer[IO] = ???
def meter: ldbc.telemetry.Meter[IO] = ???
```

```scala
libraryDependencies ++= Seq(
  // MySQL driver and Cats Effect bridge
  "@ORGANIZATION@" %% "ldbc-mysql"       % "@VERSION@",
  "@ORGANIZATION@" %% "ldbc-cats-effect" % "@VERSION@",

  // otel4s backend for the ldbc.telemetry SPI
  "@ORGANIZATION@" %% "ldbc-otel4s"      % "@VERSION@",

  // OpenTelemetry Java SDK backend
  "org.typelevel"    %% "otel4s-oteljava"                           % "1.1.0",
  "io.opentelemetry"  % "opentelemetry-exporter-otlp"               % "1.67.0" % Runtime,
  "io.opentelemetry"  % "opentelemetry-sdk-extension-autoconfigure" % "1.67.0" % Runtime,
)
```

> When using ZIO (`Task`), add `ldbc-zio` and `ldbc-zio-telemetry` (JVM only) instead of `ldbc-cats-effect`/`ldbc-otel4s`. Both traces and metrics are collected the same way.
>
> On ZIO you pass a zio-telemetry `Meter` to `ZioTelemetry.meterProvider`. It needs an `ldbc.effect.Concurrent[Task]`, so add `import ldbc.zio.given` alongside it.
>
> ```scala
> import ldbc.zio.given
> import ldbc.ziotelemetry.ZioTelemetry
>
> ZIO.serviceWithZIO[zio.telemetry.opentelemetry.metrics.Meter] { zmeter =>
>   ZioTelemetry.meterProvider(zmeter).meter("ldbc").get.map { meter =>
>     MySQLDataSource.build[Task](...).setMeter(meter)
>   }
> }
> ```
>
> **Differences from otel4s**:
>
> - zio-telemetry has no batch-callback API, so the five pool state gauges are registered as five independent observables. Each reads the pool state when it is exported, so the five values may not come from exactly the same snapshot (otel4s shares one read across all five).
> - zio-telemetry's `Meter` fixes its instrumentation scope (name, version, schema URL) when the layer is built, so `MeterBuilder`'s `withVersion` / `withSchemaUrl` and the name given to `meter(name)` are **accepted but ignored**. The scope is whatever you configured in `OpenTelemetry.metrics("...")`, and ldbc's version and schema URL are not attached. The otel4s backend does honour them.

Note that instrument names, units, descriptions and bucket boundaries live in `DbMetricSpecs` in `ldbc-telemetry`, and both `ldbc-otel4s` and `ldbc-zio-telemetry` read them. Switching backends yields the same metrics from the same definitions.

## Setup

Convert otel4s's `TracerProvider`/`MeterProvider` into the `ldbc.telemetry` SPI with `Otel4sTelemetry`, and pass them to `MySQLDataSource.withTraced`. `withTraced` returns a `MySQLDataSource` with the obtained tracer and meter already configured.

```scala mdoc:silent:nest
import cats.effect.*
import io.opentelemetry.api.GlobalOpenTelemetry
import org.typelevel.otel4s.oteljava.OtelJava
import ldbc.mysql.{ MySQLConfig, MySQLDataSource }
import ldbc.mysql.syntax.*
import ldbc.catseffect.{ *, given }
import ldbc.otel4s.Otel4sTelemetry

object Main extends IOApp.Simple:

  override def run: IO[Unit] =
    val resource = for
      otel <- Resource
                .eval(IO.delay(GlobalOpenTelemetry.get))
                .evalMap(OtelJava.fromJOpenTelemetry[IO])
      datasource <- Resource.eval(
                      MySQLDataSource.withTraced[IO](
                        MySQLConfig.default
                          .setHost("127.0.0.1")
                          .setPort(3306)
                          .setUser("user")
                          .setPassword("password")
                          .setDatabase("mydb"),
                        tracerProvider = Otel4sTelemetry.tracerProvider(otel.tracerProvider),
                        meterProvider  = Otel4sTelemetry.meterProvider(otel.meterProvider)
                      )
                    )
    yield datasource

    resource.use { datasource =>
      datasource.use { conn =>
        conn.createStatement().flatMap(_.executeQuery("SELECT 1")).void
      }
    }
```

If you want to configure them individually, you can also obtain a `Tracer`/`Meter` from the converted `TracerProvider`/`MeterProvider` and pass them to `setTracer`/`setMeter`.

```scala mdoc:compile-only
for
  tracer <- Otel4sTelemetry.tracerProvider(otel.tracerProvider).tracer("my-app").get
  meter  <- Otel4sTelemetry.meterProvider(otel.meterProvider).meter("my-app").get
yield MySQLDataSource
  .build[IO]("127.0.0.1", 3306, "user")
  .setPassword("password")
  .setDatabase("mydb")
  .setTracer(tracer)
  .setMeter(meter)
```

## Tracing

### Overview

ldbc generates an OpenTelemetry span for each database operation. Spans are created through the `exchange` mechanism, which works in conjunction with a `Mutex` to guarantee serialization of MySQL protocol operations.

### Span Names

Span names are generated following the OpenTelemetry Semantic Conventions priority:

1. `db.query.summary` if available (e.g., `SELECT users`)
2. `{db.operation.name} {target}` (e.g., `SELECT users`)
3. `{target}` only
4. Fallback: `mysql`

When `extractMetadataFromQueryText` in `TelemetryConfig` is `true` (default), operation names and table names are automatically extracted from SQL to generate dynamic span names. When `false`, fixed span names like `Execute Statement` are used.

The following is a list of the main spans generated by ldbc:

| Span Name                          | Description                                           |
|------------------------------------|-------------------------------------------------------|
| `{operation} {table}`              | `Dynamically generated from SQL (e.g., SELECT users)` |
| `Execute Statement`                | `Statement execution in fixed span name mode`         |
| `Execute Prepared Statement`       | `PreparedStatement execution in fixed span name mode` |
| `Execute Statement Batch`          | `Statement batch execution`                           |
| `Execute Prepared Statement Batch` | `PreparedStatement batch execution`                   |
| `Callable Statement`               | `CallableStatement execution`                         |
| `Create Connection`                | `Connection establishment`                            |
| `Close Connection`                 | `Connection close`                                    |
| `Deallocate Prepared Statement`    | `Server-side PreparedStatement deallocation`          |
| `Commit`                           | `Transaction commit`                                  |
| `Rollback`                         | `Transaction rollback`                                |

### Span Attributes

Each span is annotated with the following attributes:

| Attribute                 | Requirement Level        | Description                    | Example                            |
|---------------------------|--------------------------|--------------------------------|------------------------------------|
| `db.system.name`          | `Required`               | `DBMS name`                    | `mysql`                            |
| `server.address`          | `Recommended`            | `Hostname`                     | `127.0.0.1`                        |
| `server.port`             | `Conditionally Required` | `Port number`                  | `3306`                             |
| `db.namespace`            | `Conditionally Required` | `Database name`                | `mydb`                             |
| `db.query.text`           | `Opt-In`                 | `Executed SQL`                 | `SELECT * FROM users WHERE id = ?` |
| `db.collection.name`      | `Conditionally Required` | `Table name`                   | `users`                            |
| `db.operation.name`       | `Conditionally Required` | `Operation name`               | `SELECT`                           |
| `db.operation.batch.size` | `Conditionally Required` | `Batch size (2 or more)`       | `10`                               |
| `db.mysql.thread_id`      | —                        | `MySQL thread ID`              | `42`                               |
| `db.mysql.version`        | —                        | `MySQL server version`         | `8.0.32`                           |
| `error.type`              | `Conditionally Required` | `Error type (on failure only)` | `SQLException`                     |

### Error Recording

When a database operation fails, the following is recorded on the span:

- The span status is set to `Error`
- The `error.type` attribute records the error class name
- `recordException` records the stack trace as a span event
- For MySQL `ERRPacket` responses, the error code and SQLState are also recorded as attributes

### TelemetryConfig

Use `TelemetryConfig` to customize telemetry behavior.

```scala mdoc:silent:nest
import ldbc.telemetry.TelemetryConfig

// Default settings (all enabled)
val default = TelemetryConfig.default

// Disable metadata extraction from SQL (use fixed span names)
val fixed = TelemetryConfig.withoutQueryTextExtraction

// Individual settings
val custom = TelemetryConfig.default
  .withoutQueryTextExtraction      // Use fixed span names
  .withoutSanitization             // Disable query text sanitization
  .withoutInClauseCollapsing       // Disable IN clause collapsing
```

| Setting                           | Default | Description                                                                         |
|-----------------------------------|---------|-------------------------------------------------------------------------------------|
| `extractMetadataFromQueryText`    | `true`  | `Extract operation name and table name from SQL to dynamically generate span names` |
| `sanitizeNonParameterizedQueries` | `true`  | `Replace literal values in non-parameterized queries with ?`                        |
| `collapseInClauses`               | `true`  | `Collapse IN (?, ?, ?) to IN (?)`                                                   |

#### Query Sanitization

When `sanitizeNonParameterizedQueries` is enabled, string literals, numbers, NULL values, etc. in the SQL recorded in the `db.query.text` attribute are replaced with `?`. This prevents sensitive data from being included in traces.

```
-- Original SQL
SELECT * FROM users WHERE name = 'Alice' AND age > 25

-- After sanitization (value recorded in db.query.text)
SELECT * FROM users WHERE name = ? AND age > ?
```

#### IN Clause Collapsing

When `collapseInClauses` is enabled, span cardinality is kept low even when the number of parameters in IN clauses varies.

```
-- Original SQL
SELECT * FROM users WHERE id IN (?, ?, ?, ?)

-- After collapsing
SELECT * FROM users WHERE id IN (?)
```

## Metrics

### Overview

ldbc collects metrics compliant with the [OpenTelemetry Database Metrics Semantic Conventions](https://opentelemetry.io/docs/specs/semconv/db/database-metrics/). Metrics are divided into two categories: **operation metrics** and **connection pool metrics**.

### Operation Metrics

Automatically recorded for all `Statement`, `PreparedStatement`, and `CallableStatement` executions.

#### db.client.operation.duration

| Item                  | Details                                          |
|-----------------------|--------------------------------------------------|
| **Instrument Type**   | `Histogram`                                      |
| **Unit**              | `s (seconds)`                                    |
| **Stability**         | `Stable`                                         |
| **Description**       | `Duration of database client operations`         |
| **Bucket Boundaries** | `[0.001, 0.005, 0.01, 0.05, 0.1, 0.5, 1, 5, 10]` |

Recorded for all of `executeQuery`, `executeUpdate`, and `executeBatch`. Cancelled operations are not recorded.

#### db.client.response.returned_rows

| Item                  | Details                                                         |
|-----------------------|-----------------------------------------------------------------|
| **Instrument Type**   | `Histogram`                                                     |
| **Unit**              | `{row}`                                                         |
| **Stability**         | `Development`                                                   |
| **Description**       | `Number of rows returned by the query`                          |
| **Bucket Boundaries** | `[1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000]` |

Recorded only for `executeQuery`-type methods. Not recorded for `executeUpdate` or `executeBatch`.

@:callout(warning)

**Limitation with Cursor Fetch**

When `useCursorFetch=true`, a `StreamingResultSet` is used and rows are fetched incrementally in units of `fetchSize`. In this case, `db.client.response.returned_rows` records only the number of rows from the initial fetch. Rows fetched subsequently via `next()` calls are not included.

This is because the OpenTelemetry Semantic Conventions do not provide clear guidance for streaming/cursor-based ResultSets. Neither MySQL Connector/J nor the official OpenTelemetry JDBC instrumentation implement `db.client.response.returned_rows` at all, making this an industry-wide unresolved issue.

When `useCursorFetch=false` (the default), all rows are fetched at once and an accurate value is recorded.

@:@

#### Metrics Attributes

Operation metrics are annotated with the following low-cardinality attributes. Unlike trace attributes, high-cardinality attributes such as `db.query.text` and `db.mysql.thread_id` are excluded to keep metrics aggregation costs manageable.

| Attribute        | Description     | Example     |
|------------------|-----------------|-------------|
| `db.system.name` | `DBMS name`     | `mysql`     |
| `server.address` | `Hostname`      | `127.0.0.1` |
| `server.port`    | `Port number`   | `3306`      |
| `db.namespace`   | `Database name` | `mydb`      |

### Connection Pool Metrics

Recorded only when using connection pooling. All metrics carry the `db.client.connection.pool.name` attribute.

They are emitted by both `ldbc-pool` (the effect-agnostic pool) and `ldbc.connector.pool.PooledDataSource` (the original Cats Effect one).

With `ldbc-pool` you enable them by passing a `Meter` to the pool factory. This is configured independently of the driver's operation metrics, so pass the same `Meter` to both `MySQLDataSource` and `PooledDataSource` to collect both.

```scala
val meter = ... // obtained from Otel4sTelemetry.meterProvider(...).meter("ldbc").get

val datasource = MySQLDataSource.fromConfig[IO](config).setMeter(meter) // operation metrics
val pool       = PooledDataSource.fromDataSource[IO](
  poolConfig,
  datasource,
  meter = Some(meter)                                                    // pool metrics
)
```

If `meter` is omitted the pool metrics are a no-op (the pool itself behaves the same). The in-memory pool statistics are available from `pool.metrics` / `pool.status` whether or not a `Meter` is set.

@:callout(info)

**On passing the same `Meter` to two places**

`ldbc-pool` is a database-agnostic module and cannot read the `MySQLDataSource` configuration, so the `Meter` has to be given to both the data source and the pool. As a result two sets of instruments are created.

OpenTelemetry identifies instruments by name, and instruments sharing a name and descriptor aggregate into the same time series, so the exported metrics are correct and nothing is double-counted.

@:@

#### Histogram Metrics

| Metric Name                        | Unit | Description                                            |
|------------------------------------|------|--------------------------------------------------------|
| `db.client.connection.create_time` | `s`  | `Time taken to create a new physical connection`       |
| `db.client.connection.wait_time`   | `s`  | `Time waiting to acquire a connection from the pool`   |
| `db.client.connection.use_time`    | `s`  | `Time between borrowing a connection and returning it` |

#### Counter Metrics

| Metric Name                     | Unit        | Description                                 |
|---------------------------------|-------------|---------------------------------------------|
| `db.client.connection.timeouts` | `{timeout}` | `Number of connection acquisition timeouts` |

#### Gauge Metrics (Observable)

The following metrics are reported at export time via OTel's `BatchCallback`.

| Metric Name                             | Unit           | Description                                                  |
|-----------------------------------------|----------------|--------------------------------------------------------------|
| `db.client.connection.count`            | `{connection}` | `Current number of connections (state attribute: idle/used)` |
| `db.client.connection.idle.max`         | `{connection}` | `Maximum allowed number of idle connections`                 |
| `db.client.connection.idle.min`         | `{connection}` | `Minimum number of idle connections maintained`              |
| `db.client.connection.max`              | `{connection}` | `Maximum allowed number of connections`                      |
| `db.client.connection.pending_requests` | `{request}`    | `Number of requests waiting for a connection`                |

## Differences Between Traces and Metrics

ldbc uses different attributes for traces and metrics. This follows OpenTelemetry best practices to properly manage metrics cardinality.

| Attribute            | Traces | Metrics | Reason                                |
|----------------------|--------|---------|---------------------------------------|
| `db.system.name`     | ✅      | ✅       | `Low cardinality`                     |
| `server.address`     | ✅      | ✅       | `Low cardinality`                     |
| `server.port`        | ✅      | ✅       | `Low cardinality`                     |
| `db.namespace`       | ✅      | ✅       | `Low cardinality`                     |
| `db.query.text`      | ✅      | ❌       | `High cardinality, differs per query` |
| `db.collection.name` | ✅      | ❌       | `Sufficient as a span attribute`      |
| `db.mysql.thread_id` | ✅      | ❌       | `Varies per connection`               |
| `db.mysql.version`   | ✅      | ❌       | `Version info is sufficient in spans` |
| `error.type`         | ✅      | ❌       | `Error details are tracked in spans`  |

## Selective Use of Tracer/Meter

`Tracer` and `Meter` can be used independently.

```scala mdoc:compile-only
// Tracing only (no metrics)
val tracingOnly = MySQLDataSource.build[IO]("localhost", 3306, "user")
  .setTracer(tracer)

// Metrics only (no tracing)
val metricsOnly = MySQLDataSource.build[IO]("localhost", 3306, "user")
  .setMeter(meter)

// Both
val both = MySQLDataSource.build[IO]("localhost", 3306, "user")
  .setTracer(tracer)
  .setMeter(meter)

// Neither (no-op, zero performance impact)
val neither = MySQLDataSource.build[IO]("localhost", 3306, "user")
```

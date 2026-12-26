{%
laika.title = Connection pooling
laika.metadata.language = en
%}

# Connection Pooling

## Overview

`ldbc-pool` is an independent module that provides high-performance and safe database connection pooling. It is implemented in an effect-agnostic manner (`F: Concurrent`), so it can be used with any of the Cats Effect (`IO`), ZIO (`Task`), or `Fx` effects. Unlike traditional JVM thread-based pooling (such as HikariCP), it is designed to fully utilize a fiber-based concurrency model (the explanations and benchmarks below use Cats Effect as an example).

## Architecture Overview

![Connection Pool Architecture](../../img/pooling/ConnectionPoolWithCircuitBreaker.svg)

The ldbc-pool pooling system consists of the following main components:

### 1. PooledDataSource

The core component of the pool that manages the entire connection lifecycle.

Main responsibilities:
- Coordinating connection acquisition and release
- Managing pool size
- Collecting metrics
- Coordinating background tasks

### 2. ConcurrentBag

A high-performance concurrent data structure inspired by HikariCP's ConcurrentBag, but optimized for Cats Effect fibers rather than JVM threads.

Features:
- Lock-free operations
- Direct handoff between fibers
- Efficient wait queue management
- Atomic state management using `Ref[F]`

### 3. CircuitBreaker

A critical component for preventing the "Thundering Herd" problem when the database is down.

## CircuitBreaker Details

### State Transition Diagram

![Circuit Breaker State Transitions](../../img/pooling/CircuitBreakerStateTransition.svg)

### Purpose of CircuitBreaker

The CircuitBreaker pattern is implemented to solve the following problems:

1. **Thundering Herd Problem Prevention**
   - Prevents situations where a large number of clients attempt to reconnect simultaneously after the database becomes temporarily unavailable
   - This avoids further increasing the load on an already struggling database

2. **Fail Fast**
   - When the database is unresponsive, new connection attempts fail immediately
   - This prevents clients from waiting for long timeouts

3. **Gradual Recovery**
   - Carefully tests whether the service has recovered through the Half-Open state
   - Exponential backoff gradually increases retry intervals for repeated failures

### Implementation Details

```scala
trait CircuitBreaker[F[_]]:
  def protect[A](action: F[A]): F[A]
  def state: F[CircuitBreaker.State]
  def reset: F[Unit]
```

Configuration parameters:
- `maxFailures`: Number of **consecutive** failures before transitioning to Open state; a success while Closed resets the count (default: 5)
- `resetTimeout`: Time before transitioning from Open to Half-Open state (default: 60 seconds)
- `exponentialBackoffFactor`: Timeout increase factor on failure (default: 2.0)
- `maxResetTimeout`: Maximum reset timeout (default: 5 minutes)

### Operation Flow

1. **Closed State**
   - All requests are processed normally
   - Failures are counted, and the state transitions to Open when threshold is reached

2. **Open State**
   - All requests fail immediately (fail fast)
   - After reset timeout elapses, attempts to transition to Half-Open state

3. **Half-Open State**
   - Allows a single test request
   - On success: Returns to Closed state
   - On failure: Returns to Open state with exponentially increased timeout

## JVM Threads vs Cats Effect Fibers

### Differences and Characteristics of Concurrency Models

![Threads vs Fibers Comparison](../../img/pooling/ThreadsVsFibers.svg)

#### JVM Thread Characteristics (HikariCP, etc.)

**Advantages:**
- **OS-level support**: Preemptive scheduling
- **Existing ecosystem**: Many libraries and tools support
- **Debug tools**: Mature profiling and monitoring tools
- **Simple execution model**: Easy-to-understand execution flow

**Limitations:**
- **Memory usage**: 1-2MB per thread
- **Context switching**: High cost at kernel level
- **Scalability**: Practical limit of thousands of threads
- **Blocking**: Threads actually block

#### Cats Effect Fiber Characteristics (ldbc-pool)

**Advantages:**
- **Memory efficiency**: ~150 bytes per fiber
- **Lightweight context switching**: User-space switching
- **High scalability**: Millions of fibers possible
- **Semantic blocking**: Worker threads are released

**Limitations:**
- **Cooperative scheduling**: Requires explicit yield points
- **Learning curve**: Requires functional programming knowledge
- **Ecosystem**: Limited supporting libraries
- **Debug complexity**: Difficult to trace asynchronous execution flow

### Impact on Pooling Design

The characteristics of each concurrency model lead to different pooling implementation approaches:

#### Thread-based Pool (HikariCP style)
- **Pool size**: Requires careful configuration due to OS resource constraints
- **Wait strategy**: Blocking wait, utilizing dedicated thread pools
- **Use cases**: CPU-intensive tasks, integration with legacy systems
- **Operations**: Easy management with existing monitoring tools

#### Fiber-based Pool (ldbc-pool)
- **Pool size**: Larger pool sizes possible
- **Wait strategy**: Non-blocking wait, efficient resource sharing
- **Use cases**: I/O-intensive tasks, environments requiring high concurrency
- **Operations**: Requires Cats Effect-compatible monitoring and management

## Comparison with HikariCP

### Similarities

- Performance-focused design
- Lock-free data structures like ConcurrentBag
- Connection management using proxy pattern
- Automatic pool size adjustment

### Differences

| Feature             | HikariCP                  | ldbc-pool             |
|---------------------|---------------------------|----------------------------|
| Concurrency Model   | JVM Threads               | Cats Effect Fibers         |
| Blocking Handling   | Blocks threads            | Semantic blocking          |
| Scalability         | Limited by thread count   | Virtually unlimited fibers |
| CircuitBreaker      | Requires external library | Built-in                   |
| Error Handling      | Exception-based           | Functional                 |
| Resource Management | try-with-resources        | Resource                   |

### Usage Scenarios and Selection Criteria

#### When ldbc-pool is suitable:

1. **High Concurrency Environments**
   - Thousands of concurrent connection requests
   - Microservice architectures
   - Reactive applications

2. **I/O-Bound Workloads**
   - Long-running queries
   - Simultaneous access to multiple databases
   - Asynchronous processing pipelines

3. **Cats Effect Ecosystem**
   - Already using Cats Effect
   - Adopting functional programming approach
   - Type safety-focused environments

#### When thread-based pools like HikariCP are suitable:

1. **Integration with Existing Systems**
   - Legacy applications
   - Traditional frameworks like Spring Framework
   - Compatibility with JDBC-compliant tools

2. **Operational Considerations**
   - Utilizing existing monitoring and management tools
   - Leveraging existing team knowledge
   - Proven, stable implementation

3. **Simple Concurrency Requirements**
   - Moderate concurrent connection counts
   - Predictable workloads
   - CPU-intensive processing

## Returning a Connection to the Pool

When a borrowed connection is returned, the pool puts it back into the state it had when it was borrowed before handing it to the next borrower:

- statements left open by the borrower are closed;
- an open transaction is rolled back if the connection is not in auto-commit mode;
- the auto-commit mode, read-only flag, transaction isolation, schema and catalog that the borrower changed through the `Connection` API are restored. The auto-commit mode is set again only when it differs from the original one, as HikariCP does, because switching it on commits an open transaction.

@:callout(warning)
Control transactions through the `Connection` API (`setAutoCommit`, `commit`, `rollback`) or the DBIO combinators (`transaction`, `commit`, `rollback`), not with SQL statements such as `START TRANSACTION`, `BEGIN` or `SET autocommit = 0`. The pool, like MySQL Connector/J and HikariCP, only knows about the transaction state changed through the API. A transaction started with SQL and not finished before the connection is returned is not rolled back, and the next borrower continues inside it.
@:@

Session state outside the `Connection` API, such as user variables, temporary tables and named locks taken with `GET_LOCK`, is not reset either.

## Establishing Connections

`connectionTimeout` is the longest `getConnection` waits for a connection. When the pool is built with `PooledDataSource.fromDataSource`, it also bounds how long establishing one physical connection may take:

- **TCP connect**: the pool passes `connectionTimeout` to `DataSource#withConnectTimeout`. A shorter `connectTimeout` set on the data source is kept, so a data source behaves the same whether it is pooled or used directly.
- **Handshake**: the pool passes `connectionTimeout` plus 500 ms to `DataSource#withLoginTimeout`, as HikariCP hands the driver its login timeout. The pool has stopped waiting by then; the timeout is what makes an attempt against a server that accepted the TCP connection but never answers end and release its socket, instead of running on.
- **Retries**: a failed attempt to create a connection is retried while the caller is still within its `connectionTimeout`, rather than failing the acquisition at the first error.

`PoolStatus` reports the connections being established in `creating`, next to `total`, `active`, `idle` and `waiting`. `committed` (`total + creating`) is the number of connections the pool holds or has committed to establishing.

The circuit breaker protects connection creation: it opens after `maxFailures` **consecutive** failures, and a success in between resets the count.

## Background Tasks

ldbc-pool runs multiple background tasks to maintain pool health:

### HouseKeeper
- Removes expired connections
- Handles idle timeout
- Maintains minimum connection count

### AdaptivePoolSizer
- Dynamically adjusts pool size based on utilization metrics
- Scales up and down based on load
- Stabilization through cooldown periods

### KeepaliveExecutor
- Periodically validates idle connections
- Maintains connections and prevents timeouts

## Configuration Examples

### Basic Usage

```scala mdoc:silent:nest
import cats.effect.IO
import scala.concurrent.duration.*

import ldbc.dsl.*
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }
import ldbc.pool.{ ConnectionPoolConfig, PooledDataSource, PoolLogger }

// Connection information
val datasource = MySQLDataSource
  .build[IO]("localhost", 3306, "myuser")
  .setPassword("mypassword")
  .setDatabase("mydb")
  .setSSL(SSL.Trusted)

// Pool configuration
val config = ConnectionPoolConfig(
  // Pool size settings
  minConnections         = 5,               // Minimum connections
  maxConnections         = 20,              // Maximum connections
  // Timeout settings
  connectionTimeout      = 30.seconds,      // Connection acquisition timeout (default: 30s)
  validationTimeout      = 5.seconds,       // Validation timeout (default: 5s)
  idleTimeout            = 10.minutes,      // Idle timeout (default: 10min)
  maxLifetime            = 30.minutes,      // Maximum lifetime (default: 30min)
  // Validation & Health checks
  aliveBypassWindow      = 500.millis,      // Skip validation if used recently (default: 500ms)
  keepaliveTime          = Some(2.minutes), // Idle validation interval (default: none)
  // Leak detection
  leakDetectionThreshold = Some(2.minutes), // Connection leak detection (default: none)
  // Maintenance
  maintenanceInterval    = 30.seconds,      // Background cleanup interval (default: 30s)
  // Adaptive sizing
  adaptiveSizing         = true,            // Dynamic pool size adjustment (default: false)
  adaptiveInterval       = 1.minute         // Adaptive sizing check interval (default: 30s)
)

// Create the pooled datasource (pass a custom test query as an argument to fromDataSource)
val poolResource = PooledDataSource.fromDataSource[IO](
  config,
  datasource,
  connectionTestQuery = Some("SELECT 1")
)

// Use the pool
poolResource.use { pool =>
  sql"SELECT 1".query[Int].to[Option].readOnly(Connector.fromDataSource(pool))
}
```

### Pool with Metrics Tracking

```scala mdoc:silent:nest
import ldbc.effect.Resource
import ldbc.pool.*

val metricsResource = for
  tracker <- Resource.eval(PoolMetricsTracker.inMemory[IO])
  pool    <- PooledDataSource.fromDataSource[IO](
               config,
               datasource,
               metricsTracker = Some(tracker)
             )
yield (pool, tracker)

metricsResource.use { case (pool, tracker) =>
  // Use pool and monitor metrics
  for
    _       <- sql"SELECT 1".query[Int].to[Option].readOnly(Connector.fromDataSource(pool))
    metrics <- tracker.getMetrics
    _       <- IO.println(s"Total acquisitions: ${ metrics.totalAcquisitions }")
    _       <- IO.println(s"Average acquisition time: ${ metrics.acquisitionTime }")
  yield ()
}
```

### Pool with Lifecycle Hooks

```scala mdoc:silent:nest
import ldbc.sql.Connection

case class SessionContext(userId: String, startTime: Long)

val beforeHook: Connection[IO] => IO[SessionContext] = conn =>
  for
    _ <- conn.createStatement().flatMap(_.executeUpdate("SET SESSION sql_mode = 'STRICT_ALL_TABLES'"))
    startTime = System.currentTimeMillis
  yield SessionContext("user123", startTime)

val afterHook: (SessionContext, Connection[IO]) => IO[Unit] = (ctx, conn) =>
  IO.println(s"Connection used by ${ctx.userId} for ${System.currentTimeMillis - ctx.startTime}ms")

val poolWithHooks = PooledDataSource.fromDataSourceWithBeforeAfter[IO, SessionContext](
  config,
  datasource,
  before = beforeHook,
  after  = afterHook
)
```

### CircuitBreaker Configuration

CircuitBreaker is configured automatically internally, with the following default values in the current implementation:

- `maxFailures`: 5 consecutive failures (threshold for transitioning to Open state)
- `resetTimeout`: 30 seconds (time before transitioning to Half-Open state)
- `exponentialBackoffFactor`: 2.0 (backoff factor)
- `maxResetTimeout`: 5 minutes (maximum reset timeout)

## Benchmark Results

The following shows benchmark results comparing the performance of ldbc-pool and HikariCP with different thread counts. The benchmark measures concurrent performance in executing SELECT statements.

### Test Environment
- Benchmark content: Concurrent execution of SELECT statements
- Test targets: ldbc-pool vs HikariCP
- Thread counts: 1, 2, 4, 8, 16

### Result Graphs

#### Thread Count: 1
![Benchmark Result - Thread 1](../../img/pooling/Select_Thread1.svg)

#### Thread Count: 2
![Benchmark Result - Thread 2](../../img/pooling/Select_Thread2.svg)

#### Thread Count: 4
![Benchmark Result - Thread 4](../../img/pooling/Select_Thread4.svg)

#### Thread Count: 8
![Benchmark Result - Thread 8](../../img/pooling/Select_Thread8.svg)

#### Thread Count: 16
![Benchmark Result - Thread 16](../../img/pooling/Select_Thread16.svg)

### Analysis of Benchmark Results

The following trends can be observed from these benchmark results:

1. **Low Concurrency Environment (1-2 threads)**
   - Performance of both implementations shows relatively close values
   - The difference in overhead is small for simple workloads

2. **Medium Concurrency Environment (4-8 threads)**
   - As concurrency increases, the characteristics of each implementation begin to emerge
   - The impact of the fiber-based lightweight concurrency model can be observed

3. **High Concurrency Environment (16 threads)**
   - The behavioral differences between the two implementations become clear under high concurrency
   - Resource efficiency and scalability characteristics become prominent

### Performance Characteristics Discussion

The benchmark results reflect the inherent characteristics of each approach:

**ldbc-pool (Fiber-based)**
- Efficient resource utilization through lightweight concurrency primitives
- CPU usage optimization through semantic blocking
- Scalability under high concurrency

**HikariCP (Thread-based)**
- Stable performance from mature implementation
- Fairness through OS-level scheduling
- High compatibility with existing JVM toolchains

### Recommendations by Use Case

Recommendations based on benchmark results for different use cases:

1. **When low to moderate concurrency is required**
   - Both implementations provide sufficient performance
   - Choose based on existing infrastructure and team experience

2. **When high concurrency is required**
   - Consider application characteristics (I/O-centric vs CPU-centric)
   - Also consider operational requirements (monitoring, debugging, troubleshooting)

3. **For dynamic workloads**
   - Consider utilizing adaptive pool sizing
   - CircuitBreaker behavior during failures is also an important selection criterion

It's important to note that benchmark results are measurements under specific conditions, and actual application performance is influenced by many factors including workload characteristics, database configuration, and network environment. Testing with actual workloads is recommended before production deployment.

## Summary

The ldbc-pool pooling system is an implementation that leverages Cats Effect's concurrency model. By incorporating the CircuitBreaker pattern, it enhances resilience during database failures.

Fiber-based and thread-based approaches each have their strengths and weaknesses. It's important to make appropriate choices by comprehensively evaluating application requirements, existing infrastructure, team skill sets, and operational considerations.

ldbc-pool is a choice that can maximize its characteristics particularly in environments requiring high concurrency or when adopting the Cats Effect ecosystem.
{%
  laika.title = Custom Data Types
  laika.metadata.language = en
%}

# Custom Data Types

Now that we've learned how to configure [Logging](/en/tutorial/Logging.md), let's look at how to support your own data types in ldbc to write more expressive code. This page explains how to perform database operations using not only basic types but also domain-specific types.

In real applications, you often want to use domain-specific types rather than just simple basic types. For example, you might want to define custom types like `Status` or `Currency` and map them to database basic types (strings or integers). ldbc provides mechanisms to do this easily.

This chapter explains how to use custom types or unsupported types in table definitions built with ldbc.

Let's add a new column to the table definition created during setup.

```sql
ALTER TABLE user ADD COLUMN status BOOLEAN NOT NULL DEFAULT TRUE;
```

## Encoder

In ldbc, values passed to statements are represented by `Encoder`. `Encoder` is a trait for representing values to be bound to statements.

By implementing `Encoder`, you can represent values passed to statements with custom types.

### Basic Usage

Let's add a `Status` to represent the user's status in the user information. Here's an example using an `enum`:

```scala mdoc:invisible
import ldbc.dsl.*
import ldbc.dsl.codec.*
```

```scala mdoc:silent:nest
enum Status(val done: Boolean, val name: String):
  case Active   extends Status(false, "Active")
  case InActive extends Status(true, "InActive")
```

In the code example below, we define an `Encoder` for a custom type. The `contramap` method is used to specify how to convert from the custom type to a basic type (in this case, `Boolean`):

```scala mdoc:silent:nest
given Encoder[Status] = Encoder[Boolean].contramap(_.done)
```

This allows you to bind custom types to statements. Here's a specific example:

```scala mdoc:silent:nest
val program1: DBIO[Int] =
  sql"INSERT INTO user (name, email, status) VALUES (${ "user 1" }, ${ "user@example.com" }, ${ Status.Active })".update
```

### Composite Type Encoder

Encoders can also create new types by composing multiple types. You can compose types using the `*:` operator:

```scala mdoc:silent:nest
val encoder: Encoder[(Int, String)] = Encoder[Int] *: Encoder[String]
```

Composed types can also be converted to arbitrary classes. In the example below, the `to` method is used to convert from a tuple to a case class:

```scala mdoc:compile-only
case class Status(code: Int, name: String)
given Encoder[Status] = (Encoder[Int] *: Encoder[String]).to[Status]
```

In this case, the fields of the `Status` class must correspond in order. That is, `code` corresponds to the `Int` encoder, and `name` corresponds to the `String` encoder.

## Decoder

In addition to parameters, ldbc also provides `Decoder` for retrieving custom types from execution results.

By implementing `Decoder`, you can retrieve custom types from statement execution results.

### Basic Usage

The code example below shows how to use `Decoder` to convert a `Boolean` value to a `Status` type:

```scala mdoc:silent:nest
given Decoder[Status] = Decoder[Boolean].map {
  case true  => Status.InActive
  case false => Status.Active
}
```

This allows you to directly retrieve `Status` type values from query results:

```scala mdoc:silent:nest
val program2: DBIO[(String, String, Status)] =
  sql"SELECT name, email, status FROM user WHERE id = 1".query[(String, String, Status)].unsafe
```

### Composite Type Decoder

Decoders can also create new types by composing multiple types. Use the `*:` operator to compose types:

```scala mdoc:silent:nest
val decoder: Decoder[(Int, String)] = Decoder[Int] *: Decoder[String]
```

Composed types can also be converted to arbitrary classes:

```scala mdoc:compile-only
case class Status(code: Int, name: String)
given Decoder[Status] = (Decoder[Int] *: Decoder[String]).to[Status]
```

This definition allows two columns (integer and string) retrieved from the database to be automatically converted to instances of the `Status` class.

## Codec

By using `Codec`, which combines `Encoder` and `Decoder`, you can use custom types for both values passed to statements and statement execution results. This reduces code duplication and achieves consistent type conversions.

### Basic Usage

The code example below shows how to use `Codec` to integrate the `Encoder` and `Decoder` from earlier:

```scala mdoc:silent:nest
given Codec[Status] = Codec[Boolean].imap(done => if done then Status.InActive else Status.Active)(_.done)
```

### Composite Type Codec

Codecs can also create new types by composing multiple types:

```scala mdoc:silent:nest
val codec: Codec[(Int, String)] = Codec[Int] *: Codec[String]
```

Composed types can also be converted to arbitrary classes:

```scala mdoc:compile-only
case class Status(code: Int, name: String)
given Codec[Status] = (Codec[Int] *: Codec[String]).to[Status]
```

### Retrieving Encoder and Decoder Individually

Since Codec is a combination of `Encoder` and `Decoder`, you can also get the conversion process for each type individually:

```scala mdoc:silent:nest
val encoder: Encoder[Status] = Codec[Status].asEncoder
val decoder: Decoder[Status] = Codec[Status].asDecoder
```

## Converting Complex Object Structures

Since `Codec`, `Encoder`, and `Decoder` can each be composed, complex object structures can be created by combining multiple types.

This allows users to convert retrieved records into nested hierarchical data:

```scala mdoc:silent:nest
case class City(id: Int, name: String, countryCode: String)
case class Country(code: String, name: String)
case class CityWithCountry(city: City, country: Country)

// Example of retrieving joined city and country information
val program3: DBIO[List[CityWithCountry]] =
  sql"""
    SELECT c.id, c.name, c.country_code, co.code, co.name 
    FROM city c 
    JOIN country co ON c.country_code = co.code
  """.query[CityWithCountry].to[List]
```

In the example above, `CityWithCountry` objects are automatically constructed from the query results. ldbc resolves types at compile time and generates appropriate encoders and decoders.

## JSON Documents

A value stored as a JSON document, such as in a JSON column, is read and written with `Codec.json`. It takes a function that writes the value as a JSON text, and a function that reads the value from the JSON text or returns why it cannot. Any JSON library can be used. With circe:

```scala 3
import io.circe.parser.decode
import io.circe.syntax.*

case class Settings(theme: String, fontSize: Int) derives io.circe.Codec

given Codec.Json[Settings] =
  Codec.json[Settings](_.asJson.noSpaces, text => decode[Settings](text).left.map(_.getMessage))

case class Profile(id: Long, settings: Settings, backup: Option[Settings])
```

The document is written as its JSON text, and `Option[Settings]` is written and read as `NULL` for `None`. A document that the decoding function rejects, and an exception that either function throws, are reported as a decoding or encoding error, without the content of the document. A JSON document whose shape is not fixed can be read as a `String`.

Declare the codec as a `Codec.Json`, as above, so that the query builder knows the value is stored as JSON and gives its columns the JSON functions (see [Query Builder](/en/tutorial/Query-Builder.md)).

Each type has one `Codec`, so a case class stored as a JSON document uses `Codec.json`, and a case class read from the columns of a row uses `Codec.derived`. Use separate types when you need both for the same shape.

## Handling Large Objects

Since Codec, along with `Encoder` and `Decoder`, is implicitly resolved, users do not usually need to explicitly specify these types.

However, if there are many properties in a model, the implicit resolution process might become too complex and fail:

```shell
[error]    |Implicit search problem too large.
[error]    |an implicit search was terminated with failure after trying 100000 expressions.
[error]    |The root candidate for the search was:
[error]    |
[error]    |  given instance given_Decoder_P in object Decoder  for  ldbc.dsl.codec.Decoder[City]}
```

In such cases, one of the following solutions is effective:

1. Increase the search limit in compile options:

```scala
scalacOptions += "-Ximplicit-search-limit:100000"
```

However, this method may increase compilation time.

2. Manually construct explicit type conversions:

```scala mdoc:silent:nest
// Explicitly build Decoder
given Decoder[City] = (
  Decoder[Int] *: 
  Decoder[String] *: 
  Decoder[String]
).to[City]

// Explicitly build Encoder
given Encoder[City] = (
  Encoder[Int] *: 
  Encoder[String] *: 
  Encoder[String]
).to[City]
```

3. Use `Codec` to define both at once:

```scala mdoc:silent:nest
given Codec[City] = (
  Codec[Int] *: 
  Codec[String] *: 
  Codec[String]
).to[City]
```

## Practical Application Examples

Below is an example of code using domain-specific types as a more practical example:

```scala 3
// Value representing an email address
opaque type Email = String
object Email:
  def apply(value: String): Email = value
  def unapply(email: Email): String = email

// User ID
opaque type UserId = Long
object UserId:
  def apply(value: Long): UserId = value
  def unapply(userId: UserId): Long = userId

// User class
case class User(id: UserId, name: String, email: Email, status: Status)
object User:
  // Codec for User ID
  given Codec[UserId] = Codec[Long].imap(UserId.apply)(UserId.unapply)
  
  // Codec for Email
  given Codec[Email] = Codec[String].imap(Email.apply)(Email.unapply)

// Now you can retrieve and update users in a type-safe manner
val getUser: DBIO[Option[User]] = 
  sql"SELECT id, name, email, status FROM user WHERE id = ${UserId(1)}".query[User].option

val updateEmail: DBIO[Int] =
  sql"UPDATE user SET email = ${Email("new@example.com")} WHERE id = ${UserId(1)}".update
```

## Next Steps

Now you know how to use custom data types with ldbc. By defining your own types, you can write more expressive and type-safe code. You can also accurately represent domain concepts in code, reducing the occurrence of bugs.

Next, let's move on to [Query Builder](/en/tutorial/Query-Builder.md) to learn how to build type-safe queries without writing SQL directly.

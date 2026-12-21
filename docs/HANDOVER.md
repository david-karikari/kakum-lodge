# Project Handover — Kakum Lodge Cabins API

## 1. Purpose

The REST API that Kakum Lodge's front desk uses to manage cabins and bookings. The starter project already listed, created, changed and removed cabins and bookings. This work added the lab's booking rules without breaking the existing endpoints:

1. No two bookings of the same cabin may share a night.
2. Retrying a booking request (network retry) must not create a second booking.
3. Booking changes and cancellations are preserved as history.
4. Each booking has an agreed price, computed so that seasonal pricing can be added without a redesign.
5. Existing endpoints, fields and success statuses keep working.
6. Errors use appropriate HTTP statuses and one consistent error body.

Two later changes replaced the first design: data is stored in PostgreSQL instead of in memory, and every endpoint is versioned under `/api/v1`.

## 2. Architecture overview

A layered Spring Boot 4.1 application (Java 21, Spring Web MVC, Bean Validation, springdoc-openapi). Data is stored in PostgreSQL, accessed with Spring JDBC (`JdbcClient`); the schema is created and migrated by Flyway.

```
HTTP ─▶ controller ─▶ service ─────────────▶ repository (JdbcClient) ─▶ PostgreSQL
        (DTOs,        (rules, locking,        BookingRepository,          cabin, booking,
        status        idempotency, pricing,   CabinRepository,            booking_event,
        codes)        history; one            BookingHistoryRepository    idempotency_key
                      transaction per write)
          │               │
          │               ├─▶ service.BookingLocks           (which rows a write locks: SELECT … FOR UPDATE)
          │               ├─▶ service.IdempotencyRegistry      (Idempotency-Key table, advisory lock per key)
          │               └─▶ service.BookingPriceCalculator   (per-night pricing)
          ▼
   web.GlobalExceptionHandler ─▶ ApiError {timestamp, status, error, message, fields}
```

Reads take no locks. Every write is one database transaction: it locks the rows it depends on (the booking, and each cabin whose calendar or rate it reads or changes), checks the rules, writes, and appends the history event, then commits. The exclusion constraint `booking_no_overlap` on the `booking` table refuses overlapping stays even if a service check were ever skipped.

## 3. Packages and responsibilities

All under `src/main/java/com/kakum/lodge/`.

| Package | Responsibility | Classes |
| --- | --- | --- |
| (root) | Application entry point | `LodgeApiApplication` |
| `controller` | HTTP mapping under `/api/v1`, status codes, headers, OpenAPI annotations. No business rules. | `BookingController`, `CabinController`, `AvailabilityController` |
| `dto` | Request/response records exposed by the API | `BookingRequest`, `BookingResponse`, `BookingEventResponse`, `CabinRequest`, `CabinResponse`, `CabinAvailabilityResponse` |
| `service` | Business rules, transactions, row locking | `BookingService`, `CabinService`, `AvailabilityService`, `BookingLocks`, `BookingPriceCalculator`, `NightlyRatePolicy`, `FlatNightlyRate`, `IdempotencyRegistry`, `BookingCreation`, `StayDates` |
| `mapper` | Entity → response DTO conversion | `BookingMapper` (including phone masking for history), `CabinMapper` |
| `model` | Immutable domain objects | `Booking`, `Cabin`, `BookingEvent`, `BookingEventType` |
| `repository` | SQL with `JdbcClient` | `BookingRepository` (active bookings), `CabinRepository`, `BookingHistoryRepository` (append-only) |
| `exception` | Typed business errors | `NotFoundException` (404), `BadRequestException` (400, optional `fields`), `ConflictException` (409) |
| `web` | Error body and error mapping | `ApiError`, `GlobalExceptionHandler` |
| `config` | Beans, API metadata and seed data | `ClockConfig` (`Clock.systemUTC()`), `OpenApiConfig`, `SeedData` (loads `src/main/resources/seed-data.json` according to `lodge.seed.mode`) |

The schema is `src/main/resources/db/migration/V1__create_schema.sql`.

## 4. Important classes

| Class | What to know |
| --- | --- |
| `service/BookingService` | The heart of the rules. `create`, `update`, `delete` (cancel), `history`. Each write is `@Transactional`. Lock-free pre-checks in `checkRequest` (cabin exists → 404, check-out after check-in and ≤ 365 nights → 400). Under the row locks (taken through `BookingLocks`): capacity, overlap, price, save, history. The history event is written in the same transaction, so if it fails the whole write rolls back. |
| `service/BookingLocks` | `forNewBooking(cabinId, write)` locks the cabin's row. `forExistingBooking(id, targetCabinId, write)` locks the booking's row first (404 if it is gone), then its current cabin and, for a move, the target cabin, in ascending id order. Both require a running transaction (`Propagation.MANDATORY`). There is no retry loop: once the booking row is locked, nobody else can move or cancel it. |
| `service/IdempotencyRegistry` | `createOnce(key, request, creator)`: takes `pg_advisory_xact_lock(hashtext(key))`, deletes expired rows, then replays the stored response for an equal request (compared as a record), 409 for a different one, or runs the creation and stores the key in the same transaction. Keys survive restarts and are shared by all instances. Entries expire after `lodge.idempotency.ttl`. |
| `service/BookingPriceCalculator` | `totalFor(cabin, in, out)`: sums `NightlyRatePolicy.rateFor(cabin, night)` per night, `BigDecimal`, 2 decimals `HALF_UP`. Today's policy is `FlatNightlyRate`; seasonal pricing is a new `NightlyRatePolicy` bean. |
| `repository/BookingRepository` | `save` inserts or updates; it turns an exclusion-constraint violation (SQLSTATE `23P01`) into `ConflictException` (409). `lockById` reads with `FOR UPDATE`. |
| `repository/BookingHistoryRepository` | `append` (one row in `booking_event`, before/after snapshots as JSONB) and `findByBookingId`. No update or delete. No foreign key to `booking`, so a cancelled booking keeps its history. |
| `service/CabinService` | Cabin CRUD. `update` and `delete` lock the cabin's row first, the same lock booking writes take. `update` returns 409 if `sleeps` would drop below an existing booking's guests; `delete` returns 409 while the cabin has active bookings. |
| `service/StayDates` | `check(in, out)`: check-out after check-in, at most `MAX_NIGHTS = 365` nights (400). Shared by bookings and availability search. |
| `config/SeedData` | Loads the demo cabins and bookings from `seed-data.json`, priced with `BookingPriceCalculator`. `lodge.seed.mode`: `if-empty` (default) seeds only an empty database, under a table lock so two instances starting together seed once; `reset` truncates all tables, restarts the ids and reseeds (tests only); `none` loads nothing. |
| `service/AvailabilityService` | `findAvailable(in, out, guests)`: the same date checks as a booking (`StayDates.check`), then the cabins that sleep enough guests and have no overlapping booking, priced with `BookingPriceCalculator`, cheapest first. Read-only and lock-free (a snapshot). |
| `web/GlobalExceptionHandler` | Maps the three business exceptions, Bean Validation, malformed JSON, path/query type errors and missing query parameters to `ApiError`, and also 405 (with `Allow`), 415 (with `Accept`), 406, unknown URLs (404), a database lock failure or deadlock (`PessimisticLockingFailureException` → 409 "The request clashed with another change; please retry") and unexpected exceptions (generic 500, logged with the stack trace). |

## 5. API endpoints

Every endpoint is under `/api/v1`. The unversioned `/api/...` paths no longer exist (404). An incompatible change in future gets `/api/v2`.

| Method | Path | Success | Errors |
| --- | --- | --- | --- |
| GET | `/api/v1/cabins` | 200 | — |
| GET | `/api/v1/cabins/available?checkIn=&checkOut=&guests=` | 200 (list, may be empty) | 400 (missing/invalid parameter, bad dates, > 365 nights, guests < 1) |
| GET | `/api/v1/cabins/{id}` | 200 | 400 (bad id), 404 |
| POST | `/api/v1/cabins` | 201 + `Location` | 400 |
| PUT | `/api/v1/cabins/{id}` | 200 | 400, 404, 409 (`sleeps` below an existing booking's guests) |
| DELETE | `/api/v1/cabins/{id}` | 204 | 400, 404, 409 (has active bookings) |
| GET | `/api/v1/bookings?cabinId=` | 200 | 400 (bad cabinId) |
| GET | `/api/v1/bookings/{id}` | 200 | 400, 404 (unknown or cancelled) |
| POST | `/api/v1/bookings` (optional `Idempotency-Key`) | 201 + `Location` (+ `Idempotent-Replayed: true` on a replay) | 400, 404 (cabin), 409 (overlap, key reused with a different body) |
| PUT | `/api/v1/bookings/{id}` | 200 | 400, 404, 409 (overlap) |
| DELETE | `/api/v1/bookings/{id}` | 204 | 400, 404 |
| GET | `/api/v1/bookings/{id}/history` | 200 | 400, 404 (id never existed) |

Any write can also get 409 "The request clashed with another change; please retry" if PostgreSQL reports a deadlock or lock failure. The lock order makes this unexpected, but it is mapped rather than left as a 500.

`BookingResponse` = the original seven fields (`id, cabinId, checkIn, checkOut, guests, guestName, phone`) plus `nights` and `totalPrice`. Full schemas: Swagger UI at `/swagger-ui.html`, or the committed [openapi.json](openapi.json) (OpenAPI info version 1.2.0).

## 6. Business rules

| Rule | Behaviour |
| --- | --- |
| Overlap | Stays are `[checkIn, checkOut)`. Overlap iff `a.checkIn < b.checkOut && b.checkIn < a.checkOut`. Back-to-back stays are allowed. An overlap is 409, and a rejected update leaves the booking unchanged. The database enforces the same rule with the exclusion constraint `booking_no_overlap`. |
| Dates | `checkOut` must be after `checkIn` (400), and the stay may be at most 365 nights (400, `fields.checkOut`). Past dates are accepted (deferred, see §9). |
| Capacity | `guests` ≥ 1 (Bean Validation) and ≤ the cabin's `sleeps` (400, `fields.guests`). |
| Input limits | `guestName` and cabin `name` at most 100 characters, `phone` at most 30 characters of digits, spaces and `+ ( ) - . /`, `nightlyRate` greater than 0, stored and returned with 2 decimals, at most 2 decimal places (400, field named). |
| Idempotency | Optional `Idempotency-Key` (1–255 characters, not blank, otherwise 400). The same key and an equal body replay the original 201. The same key with a different body is 409. Failures don't use up the key. Keys are stored in the database for `lodge.idempotency.ttl`, so a replay works after a restart and on another instance. Keys are global, not per client: clients should send a fresh UUID per booking attempt. |
| Pricing | `totalPrice` = the sum of the nightly rate for each night, fixed when the booking is made. A cabin rate change doesn't alter existing bookings. An update re-prices only when the cabin or dates change. |
| History | CREATED / UPDATED / CANCELLED events with before/after snapshots and a UTC timestamp, oldest first. They stay available after cancellation. Seeded bookings start with empty history. Failed or replayed requests record nothing. Responses mask the phone to its last 4 characters. Event ids are unique and, for one booking, follow the order of its changes; there is no global order or gap-free guarantee across bookings. |
| Cabins | A cabin with active bookings can't be deleted (409). Its `sleeps` can't be lowered below the guests of an existing booking (409), so stored bookings always satisfy the capacity rule. |
| Availability | `GET /api/v1/cabins/available` lists cabins with `sleeps` ≥ `guests` (default 1) and no booking overlapping the stay, cheapest first, each with `nights` and the `totalPrice` a booking would get now. A snapshot: booking a listed cabin can still return 409 if someone else got there first. |
| Media types | Requests and responses are `application/json` only (415 for another body type, 406 when only another response type is accepted). |
| Errors | Every error, including 405, 406, 415, unknown URLs and unexpected 500s, uses `ApiError {timestamp, status, error, message, fields}`. A 500 never includes internal details. Conflict messages name the cabin and dates, never another guest's details. |

## 7. Configuration

`src/main/resources/application.properties`:

| Property | Default | Notes |
| --- | --- | --- |
| `server.port` | `8080` | |
| `springdoc.swagger-ui.path` | `/swagger-ui.html` | |
| `spring.datasource.url` | `jdbc:postgresql://localhost:5432/kakum_lodge` | Override with `SPRING_DATASOURCE_URL`. |
| `spring.datasource.username` | `kakum_lodge` | Override with `SPRING_DATASOURCE_USERNAME`. |
| `spring.datasource.password` | not in the repository | Set in the git-ignored `config/application.properties` in the project folder (read automatically by Spring Boot), or with `SPRING_DATASOURCE_PASSWORD`. |
| `spring.flyway.locations` | `classpath:db/migration` | Flyway applies the migrations at start-up; the schema is never created by hand. |
| `lodge.seed.mode` | `if-empty` | `if-empty`, `reset` (wipes all data; tests only) or `none`. |
| `lodge.idempotency.ttl` | `PT24H` | ISO-8601 duration. It must be positive, or startup fails. |

The tests layer `src/test/resources/config/application.properties` on top: database `kakum_lodge_test`, `lodge.seed.mode=reset`, a small connection pool (minimum idle 1, maximum 10) and `synchronous_commit = off` on test connections only.

Constants in code: `StayDates.MAX_NIGHTS = 365`, `IdempotencyRegistry.MAX_KEY_LENGTH = 255`.

## 8. Running and testing

The application and the tests need a local PostgreSQL (tested with PostgreSQL 18) with a login role `kakum_lodge` that owns two databases, `kakum_lodge` (application) and `kakum_lodge_test` (tests). Create them once in psql or pgAdmin as a superuser:

```sql
CREATE ROLE kakum_lodge LOGIN PASSWORD '<password>';
CREATE DATABASE kakum_lodge OWNER kakum_lodge;
CREATE DATABASE kakum_lodge_test OWNER kakum_lodge;
```

Then put that password in a file `config/application.properties` in the project folder, containing the single line
`spring.datasource.password=<password>`. Spring Boot reads that file automatically when started from the project
folder (tests included), and Git ignores it, so the password never enters the repository.

In pgAdmin's query tool, run each `CREATE DATABASE` on its own (it cannot run inside the transaction a multi-statement script uses). Flyway creates the tables, and the `btree_gist` extension the overlap constraint needs, on the first start; `btree_gist` is a trusted extension, so the database owner may create it.

```bash
./mvnw spring-boot:run      # http://localhost:8080, Swagger UI at /swagger-ui.html
./mvnw test                 # 184 tests, about 3 minutes
```

These need JDK 21 in `JAVA_HOME`. On Windows, use `mvnw.cmd`. Details, single-test commands and example requests are in [TESTING_GUIDE.md](TESTING_GUIDE.md).

## 9. Known limitations

- **No authentication or authorisation.** Any caller can read every booking (guest name and full phone number) and its history (guest name, phone masked to the last 4 digits). Ids are sequential. This is the main risk before real use.
- **Personal data retention.** History keeps name and phone in every snapshot permanently (the phone is masked only in responses). Idempotency rows keep them until they expire; expired rows are deleted on the next keyed POST, so they can stay longer than the TTL if no keyed POST arrives.
- **Past check-in dates are accepted.** This is deferred (Q-9), because the original test books fixed January 2027 dates.
- **Availability search is a snapshot.** It reads without locks, so a listed cabin can be booked by someone else before the client books it (the booking then gets 409).
- **Tests need a local PostgreSQL** with the `kakum_lodge_test` database; there is no embedded or containerised database for the build.
- **Stays longer than 365 nights** must be split.
- **Minimal logging.** Unexpected exceptions are logged at ERROR with the stack trace, and a database lock failure answered with 409 at WARN. Nothing else is logged.
- **Scale.** Availability search and each overlap check read the cabin's or all bookings, and history and idempotency rows grow until deleted. Both are fine for a lodge.

## 10. Future improvements

In rough order of value:

1. **Authentication and authorisation** for the front desk, and restricted access to history.
2. **Personal data policy**: retention or masking of history snapshots, and a scheduled clean-up of expired idempotency keys.
3. **Reject past check-in dates**, once the original test can use dates controlled by the injected `Clock`.
4. **Seasonal pricing**: add a `NightlyRatePolicy` that reads a rate table and register it instead of `FlatNightlyRate`.
5. **Self-contained tests**: start PostgreSQL in a container for the build, so a fresh machine needs no database set-up.
6. **Operational logging and metrics** for conflicts and lock failures, without personal data or keys.
7. **Operations**: backups, a migration review step, and connection pool sizing for the real load.

## 11. Repository notes

- Branch `main` is the submission branch. The history starts with a baseline commit (`7faa23c`), followed by one focused commit per change.
- Generated output (`target/`) and IDE folders (`.idea/`, `.vscode/`) are git-ignored.
- Database migrations are in `src/main/resources/db/migration`. Change the schema only by adding a new migration (`V2__…`), never by editing `V1__create_schema.sql`.
- `docs/` holds:
  - [IMPLEMENTATION_DECISIONS.md](IMPLEMENTATION_DECISIONS.md): every design decision, starting with a one-page summary
  - [TESTING_GUIDE.md](TESTING_GUIDE.md): how to run and read the tests, and what they do not cover
  - [API_DESIGN.md](API_DESIGN.md): the original design and approved decisions, with appendices on later changes
  - [EXISTING_SYSTEM_ASSESSMENT.md](EXISTING_SYSTEM_ASSESSMENT.md): the review of the starter project

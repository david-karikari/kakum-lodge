# Implementation Decisions

The decisions that shaped the Kakum Lodge Cabins API, in the order a reviewer is likely to ask about them. Each one names the problem, what was built, what else was considered, and the trade-off accepted. The Phase 1 decision IDs (Q-1 … Q-12, see [API_DESIGN.md §13](API_DESIGN.md)) are given where they apply.

All paths are relative to `src/main/java/com/kakum/lodge/` unless they start with `src/` or `docs/`.

The first build kept all data in memory and coordinated writes with locks inside the JVM. It was later moved to PostgreSQL (decision 21) and versioned under `/api/v1` (decision 23). Decisions 4–9 below describe the current, database-backed design; each says what it replaced.

## Decisions at a glance

| # | Question | Decision | Why, in one line |
| --- | --- | --- | --- |
| 1 | When do two stays overlap? | Half-open `[checkIn, checkOut)` | The check-out day is free, so back-to-back stays are allowed |
| 2 | What does an update compare against? | Active bookings, excluding itself | A booking never conflicts with its own dates |
| 3 | How are errors reported? | Typed exceptions → one `ApiError` body for every error, including 405/415/404/500 | One shape for clients to parse; status codes say what kind of error |
| 4 | How is double-booking prevented under concurrency? | PostgreSQL row lock on the cabin around check-then-write, plus an exclusion constraint as a backstop | Different cabins are booked in parallel; works across instances |
| 5 | How is deadlock avoided? | Booking row before cabin rows; cabin rows in ascending id order; a deadlock that still happens is a 409 | A fixed order cannot form a cycle |
| 6 | What if a booking moves while being updated? | Lock the booking's row first, then its cabins | Once the booking is locked, nobody else can move it; no retry loop |
| 7 | How is creation made retry-safe? | Client `Idempotency-Key` stored in the database with the booking; advisory lock per key; replay the original 201; 409 on reuse with another body | Only the client knows whether two identical requests are one retry |
| 8 | Where is history kept? | Separate append-only table with JSON snapshots | Existing reads stay unchanged; disputes can be reconstructed |
| 9 | What if history cannot be written? | Write and history in one transaction: both commit or neither | Never report success without a history record, and never show a change that is later undone |
| 10 | How is a stay priced? | Per night through a `NightlyRatePolicy`, stored on the booking | Seasonal pricing is a new policy class; agreed prices never move |
| 11 | How long may a stay be? | At most 365 nights, checked before locking | Pricing work stays bounded and locks stay short |
| 12 | Capacity and deleting cabins | Guests ≤ `sleeps`; no delete or shrink below existing bookings (409) | Stored bookings always satisfy the rules |
| 13 | What crosses the HTTP boundary? | DTOs only | The contract is independent of the domain classes |
| 14 | Where does time come from? | Injected `Clock` | Expiry and timestamps are testable |
| 15 | How much abstraction? | Concrete classes, plus one interface where a second use is already announced (pricing); one error log line for unexpected exceptions | No interfaces or frameworks without a known second use |
| 16 | How is the project built? | Maven wrapper; baseline commit first | Builds with only a JDK; changes are reviewable |
| 17 | Past check-in dates? | Still accepted (deferred) | The original test uses fixed 2027 dates |
| 18 | Improvement beyond the brief | Availability search with price quotes | Answers the desk's real question with the booking's own rules |
| 19 | How much input is accepted? | Names ≤ 100; phone ≤ 30 characters of digits and separators; rates > 0 in whole cents, always shown with 2 decimals; every missing field reported at once | Bounded storage, no free text, correct money; 400 names the field |
| 20 | Which content types? | `application/json` only, declared on every endpoint | The documented contract is the only accepted one |
| 21 | Where is data stored? | PostgreSQL through Spring JDBC `JdbcClient`, schema by Flyway | Durable, multi-instance safe; keeps the immutable model and the repository API |
| 22 | How is seed data loaded now that data persists? | `lodge.seed.mode`: `if-empty` (default), `none`; tests reseed before every test method | A restart keeps the data; tests start from a known state |
| 23 | How is the API versioned? | URL path prefix `/api/v1`; the unversioned paths are removed | Visible in every URL and in OpenAPI; a breaking change gets `/api/v2` |

---

## 1. Half-open stays for overlap detection

| | |
| --- | --- |
| **Problem** | Two bookings of the same cabin must never share a night (requirement 1), but a guest leaving on the 23rd must not block a guest arriving on the 23rd. |
| **Selected approach** | A stay is the half-open interval `[checkIn, checkOut)`. Two stays overlap if and only if `existing.checkIn < new.checkOut && new.checkIn < existing.checkOut`. Implemented once in `Booking.overlaps(LocalDate, LocalDate)` and used by `BookingService.ensureNoOverlap`. |
| **Alternatives considered** | Closed intervals `[checkIn, checkOut]` (would reject back-to-back stays); comparing every night in both stays (correct but slower and more code). |
| **Reason** | The two-comparison formula is the standard, symmetric test for half-open intervals, covers every case (inside, containing, partial either side, identical) and matches how hotels count nights. |
| **Trade-offs** | None material. The rule must be applied under the cabin's row lock to be safe (decision 4). The database states the same rule a second time, as `daterange(check_in, check_out, '[)')` in the exclusion constraint, so the two must be kept in step. |
| **Files** | `model/Booking.java` (`overlaps`), `service/BookingService.java` (`ensureNoOverlap`), `src/main/resources/db/migration/V1__create_schema.sql` (`booking_no_overlap`), `src/test/java/com/kakum/lodge/model/BookingOverlapTest.java` |

## 2. Overlap is checked against active bookings only, excluding the booking being updated

| | |
| --- | --- |
| **Problem** | An update that keeps (or shortens) its own dates must not conflict with itself; cancelled bookings must free their nights. |
| **Selected approach** | `ensureNoOverlap(cabinId, in, out, excludedBookingId)` scans `BookingRepository.findByCabinId` (active bookings only) and skips `excludedBookingId`. Updates to another cabin are checked against the *target* cabin. |
| **Alternatives considered** | Soft-deleting cancelled bookings with a status flag (would change `GET /{id}` after cancel from 404, breaking the original `deletesABooking` test). |
| **Reason** | Keeps the original API behaviour; cancelled bookings live on in history instead (decision 8). |
| **Trade-offs** | A cancelled booking cannot be "un-cancelled"; that was never a requirement. |
| **Files** | `service/BookingService.java` (`create`, `update`, `ensureNoOverlap`), `repository/BookingRepository.java` |

## 3. Business-rule errors as typed exceptions mapped in one place

| | |
| --- | --- |
| **Problem** | Phase 0 found two different error body shapes and no `409` (requirement 6). |
| **Selected approach** | The service throws `NotFoundException` (404), `BadRequestException` (400, with an optional `fields` map) and `ConflictException` (409). `GlobalExceptionHandler` maps them, plus Bean Validation, malformed JSON, path/query type errors and missing query parameters, to the unchanged `ApiError {timestamp, status, error, message, fields}` body. Framework errors use it too: 405 (keeping the `Allow` header), 415 (keeping `Accept`), unknown URLs (404), other framework errors with their own status, and any unexpected exception as a generic 500. A database deadlock or lock failure (`PessimisticLockingFailureException`) is a 409 "The request clashed with another change; please retry", logged at WARN with the database's message. The Phase 2 brief first left 405/415 on Spring's default body; the final marking review showed that clients then had to parse two shapes, so they were brought into `ApiError`. |
| **Alternatives considered** | `ResponseStatusException` from the service (ties the service to HTTP); RFC 7807 `ProblemDetail` (would change the existing error contract). |
| **Reason** | One error shape for every rule the API owns, without breaking clients that already parse `ApiError`. |
| **Trade-offs** | The catch-all logs the unexpected exception with its stack trace and returns a generic message, so the client learns nothing internal and the operator still sees the cause. Because the handlers return `ResponseEntity` without `@ResponseStatus`, springdoc does not add 405/415/500 to every operation in OpenAPI. |
| **Files** | `exception/*.java`, `web/GlobalExceptionHandler.java`, `src/test/java/com/kakum/lodge/api/ErrorContractApiTest.java`, `UnexpectedErrorApiTest.java` |

## 4. Database row locks for check-then-write, with an exclusion constraint as backstop (Q-10)

| | |
| --- | --- |
| **Problem** | "Check the calendar, then save" is two steps. Two concurrent requests for the same nights could both pass the check and both save. |
| **Selected approach** | Every write is one `@Transactional` method. Before checking anything that depends on a cabin's calendar or rate, it locks that cabin's row with `SELECT … FOR UPDATE` (`CabinRepository.lockById`), so a second write to the same cabin waits until the first commits and then sees its result. Booking create (target cabin), update (booking, current and target cabin), cancel (booking and current cabin), cabin update and cabin delete all take the lock; `BookingLocks` decides which rows a booking write needs. Reads take no lock. The `booking` table also has the exclusion constraint `booking_no_overlap` (`EXCLUDE USING gist (cabin_id WITH =, daterange(check_in, check_out, '[)') WITH &&)`, using the `btree_gist` extension); if a write ever got past the service check, `BookingRepository.save` turns the violation (SQLSTATE `23P01`) into the usual 409. |
| **Alternatives considered** | The exclusion constraint alone (no locks; the database would refuse the second booking, but the capacity and rate checks against the cabin would still race, and every conflict would surface as a constraint error rather than a message naming the clashing dates); `SERIALIZABLE` isolation (correct, but every conflict becomes a serialization failure the client must retry); optimistic versioning (a version column on cabins and a retry loop on every write); one global lock (Q-10 alternative: serialises every cabin). |
| **Reason** | Same-cabin writes are serialised and different cabins run in parallel, as the brief requires. Because the locks are in PostgreSQL, they also coordinate several application instances. The constraint makes "no shared night" a property of the data, not only of the code path. |
| **Trade-offs** | Each write holds a database connection and row locks for its whole transaction, so checks before locking (`checkRequest`, the 365-night limit) keep invalid requests from waiting. The overlap rule is written twice, in Java and in SQL. |
| **Earlier design** | One `ReentrantLock` per cabin in the JVM (`CabinLockRegistry`, now deleted). It could not coordinate two instances and was lost with the in-memory data. |
| **Files** | `service/BookingLocks.java`, `service/BookingService.java`, `service/CabinService.java`, `repository/CabinRepository.java` and `repository/BookingRepository.java` (`lockById`, `save`), `src/main/resources/db/migration/V1__create_schema.sql`; tests `BookingLocksTest`, `BookingConcurrencyTest`, `BookingRepositoryTest.theDatabaseRefusesOverlappingStaysInOneCabinEvenWithoutTheServiceCheck` |

## 5. Fixed lock order to prevent deadlock

| | |
| --- | --- |
| **Problem** | Moving a booking from cabin 1 to cabin 3 needs both cabins locked. If another request moves a booking from 3 to 1 and each takes "its" cabin first, they wait for each other. |
| **Selected approach** | One order everywhere: idempotency key (decision 7), then the booking row, then cabin rows in ascending id order (`BookingLocks.forExistingBooking` sorts the distinct ids). A booking row is never locked while a cabin row is held. If PostgreSQL still detects a deadlock or a lock failure, it aborts one transaction, which rolls back, and `GlobalExceptionHandler` answers `409 "The request clashed with another change; please retry"`. |
| **Alternatives considered** | Relying only on PostgreSQL's deadlock detection (correct, but every detected deadlock costs a rolled-back request and a wait of `deadlock_timeout`); `NOWAIT` or a lock timeout with back-off (more code, and a timeout is a guess). |
| **Reason** | A single global order makes a wait cycle impossible; the 409 mapping covers anything unforeseen without a 500. |
| **Trade-offs** | Every caller must take its locks through `BookingLocks` or `CabinService`'s own lock, in that order. |
| **Earlier design** | The same ascending cabin order, applied to JVM locks. |
| **Files** | `service/BookingLocks.java`, `service/IdempotencyRegistry.java`, `web/GlobalExceptionHandler.java` (`lockFailure`); test `BookingConcurrencyTest.oppositeCabinMovesDoNotDeadlockAndKeepCalendarsConsistent` |

## 6. Lock the booking first for update and cancel

| | |
| --- | --- |
| **Problem** | To lock the right cabin for an update or cancel, the service must know which cabin the booking is in. Another request may move or cancel the booking between reading it and locking its cabin. |
| **Selected approach** | `BookingLocks.forExistingBooking` locks the booking's row first (`BookingRepository.lockById`, `FOR UPDATE`). From then on nobody else can move or cancel it, so the cabin it reports is final; then it locks that cabin and, for a move, the target cabin. If the booking was cancelled before the lock was granted, the locked read finds nothing and the request is a 404. |
| **Alternatives considered** | Read the cabin, lock it, re-read and retry if the booking moved (the earlier design: needed a retry limit and could give up with 409 under repeated moves); lock every cabin for every update (serialises everything). |
| **Reason** | With row locks available, locking the booking itself removes the race instead of detecting it, so there is no retry loop and no "retries exhausted" 409. |
| **Trade-offs** | One more locked row per update or cancel. |
| **Earlier design** | Read-lock-recheck-retry with at most 10 attempts, then 409. Removed with the move to PostgreSQL. |
| **Files** | `service/BookingLocks.java` (`forExistingBooking`), `repository/BookingRepository.java` (`lockById`); tests `BookingLocksTest`, `BookingConcurrencyTest.cancellationRacingWithACabinChangeNeverResurrectsTheBooking` |

## 7. Idempotency-Key stored in the database, serialised by an advisory lock (Q-2, Q-3)

| | |
| --- | --- |
| **Problem** | A network retry of a booking `POST` created a second booking (requirement 2). |
| **Selected approach** | Optional `Idempotency-Key` header (1–255 characters, not blank). `IdempotencyRegistry.createOnce` runs in the booking's transaction: it takes `pg_advisory_xact_lock(hashtext(key))`, deletes expired rows from `idempotency_key`, and then: no row → create the booking and insert `(key, request, response, stored_at)` in the same transaction; equal request (the stored JSON read back and compared as a record) → replay the stored response with `Idempotent-Replayed: true`; different request → 409. A failed creation rolls back, so it stores nothing. Rows expire after `lodge.idempotency.ttl` (default `PT24H`), measured with the injected `Clock`; a non-positive TTL stops start-up. |
| **Alternatives considered** | A unique key insert first and wait on the conflict (works, but a concurrent duplicate would need special handling of the unique violation to replay rather than fail); a status column with an "in progress" row (Phase 1 Q-2's immediate 409; the Phase 2 brief chose waiting and replaying instead); deduplicating by request content without a key (would block genuine identical bookings); keeping keys in memory (the earlier design: lost on restart, not shared between instances). |
| **Reason** | The advisory lock makes concurrent duplicates, on any instance, wait for the first and then replay it, with no spurious error. Storing the key with the booking means a key exists exactly when its booking was committed. Replays work after a restart and on another instance. |
| **Trade-offs** | Different keys with the same 32-bit hash briefly wait for each other. Each keyed POST runs one indexed `DELETE` of expired rows; expired rows stay until the next keyed POST. The table holds the guest's name and phone for the TTL. Keys are global, not per client (there is no authentication): two clients choosing the same key would see a replay or a 409, so the OpenAPI description and README tell clients to use a fresh UUID per booking attempt. |
| **Earlier design** | An in-memory map guarded by 64 striped JVM locks. |
| **Files** | `service/IdempotencyRegistry.java`, `service/BookingCreation.java`, `controller/BookingController.java` (`create`); tests `IdempotencyRegistryTest` (including `keysSurviveARestartBecauseTheyAreStoredInTheDatabase`), `BookingIdempotencyApiTest`, `HttpConcurrencyRestAssuredTest`, `BookingTransactionTest.aRolledBackKeyedCreationStoresNoKeySoTheRetryCreatesTheBooking` |

## 8. Separate append-only history table with JSON snapshots (Q-1, Q-6)

| | |
| --- | --- |
| **Problem** | Cancelling erased a booking and updates overwrote previous values (requirement 3). |
| **Selected approach** | `BookingHistoryRepository.append` inserts a row into `booking_event` for every CREATED, UPDATED and CANCELLED, with the `before` and `after` versions of the booking as JSONB snapshots. The table has no foreign key to `booking`, so a cancelled booking's history stays when its row is deleted. Event ids come from an identity column: unique, and in order of changes for one booking (its events are written under its locks), but with no global order or gap-free guarantee across bookings. Exposed read-only at `GET /api/v1/bookings/{id}/history` (Q-1). Seeded bookings start with an empty history (Q-6). Responses mask the phone to its last 4 characters, because history is readable without authentication and keeps cancelled bookings. |
| **Alternatives considered** | A status column on bookings (soft delete; changes existing endpoints); event sourcing (rebuild bookings from events: far more than needed); one column per booking field instead of JSON (a migration for every new booking field). |
| **Reason** | Existing endpoints keep their exact behaviour; history is complete and has no update or delete method. A JSON snapshot keeps a past version exactly as it was. |
| **Trade-offs** | History grows forever and keeps personal data. The snapshot's field names are part of the stored data, so renaming one needs a migration. |
| **Earlier design** | An in-memory map of immutable per-booking lists with one append lock, which also gave a global event order. |
| **Files** | `repository/BookingHistoryRepository.java`, `model/BookingEvent.java`, `model/BookingEventType.java`, `dto/BookingEventResponse.java`; tests `BookingHistoryRepositoryTest`, `BookingServiceTest$History`, `BookingHistoryAndPricingApiTest` |

## 9. Write and history in one transaction

| | |
| --- | --- |
| **Problem** | The booking write and its history event must never disagree: no change without an event, and no event for a change that did not happen. |
| **Selected approach** | `BookingService.create`, `update` and `delete` are `@Transactional`. The history event is appended in the same transaction as the booking write (and the idempotency key, decision 7). If the append fails, the exception rolls the whole transaction back and propagates as a 500. |
| **Alternatives considered** | Writing history asynchronously or from an outbox (could lag; more machinery than a single database needs); ignoring append failures (would report success without history); compensating by undoing the write (the earlier design). |
| **Reason** | A caller never receives success for a change that has no history event, and, because nothing is visible before commit, no reader ever sees a change that is later reverted. |
| **Trade-offs** | History and bookings must live in the same database. |
| **Earlier design** | Without a database, a failed append was compensated by undoing the write (best effort); lock-free readers could briefly see the change before it was undone. |
| **Files** | `service/BookingService.java` (`create`, `update`, `delete`, `record`); tests `BookingTransactionTest`, `BookingServiceTest$History.failedOperationsRecordNothing` |

## 10. Price calculated per night, stored on the booking (Q-7, Q-8)

| | |
| --- | --- |
| **Problem** | No pricing existed; future seasonal pricing must not need a redesign (requirement 4), and a rate change must not alter prices already agreed. |
| **Selected approach** | `BookingPriceCalculator.totalFor` asks a `NightlyRatePolicy` for the rate of each night in `checkIn.datesUntil(checkOut)` and sums them with `BigDecimal`, rounded to 2 decimals `HALF_UP`. Today's policy, `FlatNightlyRate`, returns the cabin's rate; seasonal pricing is a new policy bean, with no change to the calculator, the services or the API. The total is stored on `Booking.totalPrice` at creation. An update re-prices only if the cabin or dates change (Q-8); guest-detail changes keep the agreed price. Only the total is stored, not a per-night breakdown (Q-7). Responses add `nights` and `totalPrice`. |
| **Alternatives considered** | `nights × rate` (cannot express a stay crossing a season boundary); a `protected` method to override (the first version; it made seasons a subclass or an edit to the calculator); computing the price on every read (would change existing bookings when the rate changes). |
| **Reason** | The brief names seasonal pricing as the coming change, so the rate is behind a one-method interface: the change is a new class (open/closed), and the calculator depends on the abstraction, not on today's rule. Agreed prices are stable. |
| **Trade-offs** | Work is proportional to the number of nights, which is why stays are capped at 365 nights (decision 11). |
| **Files** | `service/BookingPriceCalculator.java`, `service/NightlyRatePolicy.java`, `service/FlatNightlyRate.java`, `model/Booking.java` (`totalPrice`, `isSameStay`), `service/BookingService.java` (`priceForUpdate`); tests `BookingPriceCalculatorTest`, `BookingServiceTest$Pricing` |

## 11. Maximum stay of 365 nights, checked before locking

| | |
| --- | --- |
| **Problem** | The Phase 3 review found that an unbounded stay was priced night by night *under the cabin lock*: a year-100000 check-out held the lock for 4.3 s; a far larger one was saved but returned 500 and broke the booking list. (This was found in the in-memory design; pricing still runs under the cabin's row lock.) |
| **Selected approach** | `StayDates.MAX_NIGHTS = 365`; `checkRequest` rejects longer stays with `400 "Stay is too long"`, `fields.checkOut`, before any lock is taken. |
| **Alternatives considered** | Pricing outside the lock (the cabin's rate could change between pricing and saving); capping only the year (a typo like 2207 would still be accepted). |
| **Reason** | Removes the denial-of-service and overflow in one small rule; real lodge stays are far shorter. |
| **Trade-offs** | Stays longer than a year must be split. The limit is a constant, not configuration. |
| **Files** | `service/StayDates.java` (`MAX_NIGHTS`, `check`), `service/BookingService.java` (`checkRequest`); tests `BookingServiceTest$StayLength`, `BookingRulesApiTest.aStayLongerThan365NightsIs400AndIsNotStored` |

## 12. Capacity and cabin deletion rules (Q-4, Q-5)

| | |
| --- | --- |
| **Problem** | Guests were never checked against `sleeps`; deleting a cabin orphaned its bookings. |
| **Selected approach** | More guests than `sleeps` → `400`, `fields.guests` (checked under the cabin's row lock against the current cabin). Deleting a cabin that still has active bookings → `409`. Lowering a cabin's `sleeps` below the largest party already booked into it → `409` (added after the final acceptance audit, AUD-1: otherwise those bookings broke the capacity rule and could no longer be edited). The check runs under the same cabin row lock as booking writes, so a capacity cut and a large booking can't both succeed. |
| **Alternatives considered** | Leaving both as they were; cascading cancellation of the cabin's bookings. |
| **Reason** | Approved in Phase 1; both prevent invalid data with a clear status. |
| **Trade-offs** | Visible behaviour changes, listed in the README. |
| **Files** | `service/BookingService.java` (`checkCapacity`), `service/CabinService.java` (`update`, `delete`); tests `BookingServiceTest$Capacity`, `BookingRulesApiTest`, `BookingConcurrencyTest.aCapacityCutRacingWithALargeBookingNeverLeavesTheCabinOverbooked`, `BookingConcurrencyTest.aCapacityCutWaitsForAnUnfinishedBookingAndThenRefusesToOverbook` |

## 13. DTOs at the boundary, domain objects inside

| | |
| --- | --- |
| **Problem** | Controllers must not leak domain classes, so the API contract and the model can evolve separately. |
| **Selected approach** | Controllers accept `BookingRequest`/`CabinRequest` and return `BookingResponse`, `CabinResponse`, `BookingEventResponse` (records). `BookingMapper` and `CabinMapper` (package `mapper`) convert entities to responses, so the services hold only business rules. `BookingMapper` also masks phones in history snapshots. |
| **Alternatives considered** | Returning `Booking` directly (exposes internals, couples the JSON to the model); a mapping library (a dependency for a handful of fields). |
| **Reason** | Explicit, compile-checked mapping; the original request DTOs are unchanged. |
| **Trade-offs** | A few lines of mapping code per type. |
| **Files** | `dto/*.java`, `mapper/BookingMapper.java`, `mapper/CabinMapper.java`; test `BookingMapperTest` |

## 14. Injected `Clock`

| | |
| --- | --- |
| **Problem** | Idempotency expiry and history timestamps depend on the current time, which tests must control. |
| **Selected approach** | `ClockConfig` provides `Clock.systemUTC()`; `IdempotencyRegistry` and `BookingService` take a `Clock`. Tests use `support/MutableClock`. |
| **Alternatives considered** | `Instant.now()` everywhere (untestable expiry); sleeping in tests (slow and flaky). |
| **Reason** | Deterministic TTL tests without waiting. |
| **Trade-offs** | `ApiError.timestamp` still uses `Instant.now()` (pre-existing, not time-sensitive). |
| **Files** | `config/ClockConfig.java`, `service/IdempotencyRegistry.java`, `service/BookingService.java`, `src/test/java/com/kakum/lodge/support/MutableClock.java` |

## 15. One interface where change is announced, no frameworks, and minimal logging

| | |
| --- | --- |
| **Problem** | The lab assesses SOLID and maintainability; unnecessary abstraction is itself a defect. |
| **Selected approach** | Concrete classes with constructor injection. Each new class has one job (`BookingLocks`, `IdempotencyRegistry`, `BookingPriceCalculator`, `BookingHistoryRepository`). `BookingLocks` was split out of `BookingService` after the final review, so the service states the booking rules and `BookingLocks` decides which rows a write must lock. Dependencies were added only for the database: Spring JDBC, Flyway and the PostgreSQL driver (decision 21); REST Assured was already in the POM and is now used. Logging is limited to one ERROR line, with stack trace, for an unexpected exception (`GlobalExceptionHandler.unexpected`) and one WARN line for a database lock failure (`GlobalExceptionHandler.lockFailure`): business errors are returned to the caller as 4xx, and wider logging would risk writing guest names, phone numbers or idempotency keys to logs. |
| **Alternatives considered** | Interfaces for every service and repository; Spring Retry around writes; structured logging. |
| **Reason** | Each would add code without a second implementation or a current need. Pricing is the exception: the business has announced seasonal rates, so `NightlyRatePolicy` has a known second implementation (decision 10). Tests use the real components against the test database (`ServiceFixture`) and replace one only where a failure must be forced (`@MockitoSpyBean` in `BookingTransactionTest`, a mocked service in `UnexpectedErrorApiTest`). |
| **Trade-offs** | There is no repository interface; the move to PostgreSQL rewrote the repository classes behind the same method names, and the services barely changed. Operators see no log line for an ordinary 409 (overlap, capacity, key reuse). |
| **Files** | whole `src/main` |

## 16. Toolchain: Maven wrapper and Git baseline (Q-12)

| | |
| --- | --- |
| **Problem** | No Maven on `PATH`, no wrapper, and no version control at the start. |
| **Selected approach** | A Git baseline commit before any change (`7faa23c`), focused commits per change. A script-only Maven wrapper (`mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, Maven 3.10.1) was added in Phase 4. `.gitattributes` keeps `mvnw` with LF and `*.cmd` with CRLF line endings. |
| **Alternatives considered** | Requiring a local Maven install. |
| **Reason** | Anyone with JDK 21 and a local PostgreSQL (see TESTING_GUIDE §1) can build with `./mvnw test`. |
| **Trade-offs** | The first wrapper run downloads Maven 3.10.1 from Maven Central. |
| **Files** | `mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, `.gitattributes` |

## 17. Past check-in dates are still accepted (Q-9, deferred)

| | |
| --- | --- |
| **Problem** | Phase 0 found past check-in dates are accepted. |
| **Selected approach** | Not changed. The original test `BookingApiTest.createsABooking` (whose assertions must not change; only its URLs were moved to `/api/v1`, decision 23) books fixed dates in January 2027; a "no past dates" rule would make it fail after that date. |
| **Alternatives considered** | `@FutureOrPresent` on `checkIn`. |
| **Reason** | Preserving the existing tests is a hard requirement. |
| **Trade-offs** | The front desk can book dates that have passed. Revisit together with test dates controlled by the injected `Clock`. |
| **Files** | `dto/BookingRequest.java`, `src/test/java/com/kakum/lodge/BookingApiTest.java` |

## 18. Availability search as the improvement beyond the brief

| | |
| --- | --- |
| **Problem** | To find a free cabin for a caller's dates and party size, the front desk had to try bookings one cabin at a time until one did not return `409`, and could not quote a price before a booking existed. |
| **Selected approach** | `GET /api/v1/cabins/available?checkIn=&checkOut=&guests=` (guests defaults to 1). `AvailabilityService` applies the booking's own date checks (`StayDates.check`, a small shared rule, so the messages match and neither service depends on the other), keeps cabins with `sleeps ≥ guests` and no active booking overlapping `[checkIn, checkOut)` (`Booking.overlaps`), quotes each with `BookingPriceCalculator.totalFor`, and sorts cheapest first, then by id. Missing or unreadable query parameters return `ApiError` with the parameter in `fields`. |
| **Alternatives considered** | Query parameters on `GET /api/v1/cabins` (would change the response of an existing endpoint); a per-cabin calendar endpoint (answers "when is cabin 2 free", not the caller's question); taking cabin row locks for a consistent multi-cabin view (slows bookings for no real gain, since the result can be stale a moment later anyway); a separate pricing rule for quotes (would drift from the booking price). |
| **Reason** | It removes trial-and-error bookings and gives the desk a price to quote, using exactly the rules that bookings use, so a quote is the price the booking gets and seasonal pricing reaches quotes with no extra work. |
| **Trade-offs** | A snapshot: a listed cabin can be booked by someone else before the client books it; the booking then returns the usual `409`. Work is proportional to bookings × cabins, fine at lodge scale. `/api/v1/cabins/available` is a literal path next to `/api/v1/cabins/{id}`; Spring matches the literal first, and a test checks the existing cabin endpoints still work. |
| **Files** | `service/AvailabilityService.java`, `controller/AvailabilityController.java`, `dto/CabinAvailabilityResponse.java`, `web/GlobalExceptionHandler.java` (`missingParameter`, date message); tests `AvailabilityServiceTest`, `CabinAvailabilityApiTest`, `OpenApiDocumentationTest` |

## 19. Input limits on free text and money (marking review)

| | |
| --- | --- |
| **Problem** | `guestName`, `phone` and a cabin `name` had no length limit, so arbitrarily large strings were stored and copied into every history snapshot and into the idempotency registry. A `nightlyRate` such as `100.005` was accepted, although money is kept to 2 decimal places. |
| **Selected approach** | Bean Validation on the request DTOs: `@Size(max = 100)` on `guestName` and cabin `name`, `@Size(max = 30)` and `@Pattern` (digits, spaces and `+ ( ) - . /`, starting with `+` or a digit) on `phone`, `@Digits(integer = 7, fraction = 2)` and `@DecimalMin("0.00", inclusive = false)` on `nightlyRate`. Violations are the usual `400` "Invalid request" with the field named, e.g. `{"guestName":"must be at most 100 characters"}`. The limits are constants on the records and appear in OpenAPI as `maxLength`. |
| **Alternatives considered** | Truncating silently (loses data without telling the client); rounding the rate (changes what the client asked for); a strict E.164 phone format (front desks write numbers in many formats, so the pattern allows the usual separators but no letters or other text). |
| **Reason** | Bounded memory and history size, no free text stored and echoed back as a phone number, no accidental free cabins, and prices that are always whole cents, with a clear error instead of a surprise. |
| **Trade-offs** | A request contract change: inputs that were accepted before now get `400`. The limits are generous (100 characters for a name, 30 for a phone with spaces and separators), and no seeded or original-test value is affected. Phone extensions written with letters (`ext. 12`) are rejected. |
| **Follow-up (final marking)** | Two gaps were closed later. `Cabin` stores the rate with 2 decimals, so `800` and `800.5` come back as `800.00` and `800.50` like every other amount. `guests` and `sleeps` became `Integer` with `@NotNull`, so a body missing several fields, even `{}`, gets one `400` naming all of them; as a primitive `int`, a missing count stopped JSON parsing at the first field. The original tests are unaffected. |
| **Files** | `dto/BookingRequest.java`, `dto/CabinRequest.java`, `model/Cabin.java`; tests `src/test/java/com/kakum/lodge/api/InputLimitsApiTest.java`, `OpenApiDocumentationTest` |

## 20. JSON only, declared on every endpoint (final review)

| | |
| --- | --- |
| **Problem** | springdoc brings `jackson-dataformat-yaml` onto the classpath, so Spring registered a YAML converter for the whole API. YAML request bodies were accepted and YAML was returned on request, although no document mentioned it, and OpenAPI advertised responses as `*/*`. |
| **Selected approach** | Each controller declares `produces = application/json`, and each POST and PUT `consumes = application/json`. A YAML (or any other) body is `415` with `Accept: application/json`; a client that accepts only another type gets `406`. Error responses always set `Content-Type: application/json`, so even a `406` is a readable `ApiError`. OpenAPI now shows `application/json` for every request and response. |
| **Alternatives considered** | Removing the YAML converter globally (tried: the converter list hook did not affect the converters Spring Boot registers, and it would hide the decision in configuration); documenting YAML as supported (adds a second format to test and maintain, with no client asking for it). |
| **Reason** | One explicit, documented content type, visible on the controllers and in OpenAPI. |
| **Trade-offs** | Clients that sent YAML (none known) now get `415`. springdoc's own `/v3/api-docs.yaml` is unaffected. |
| **Files** | `controller/*.java`, `web/GlobalExceptionHandler.java` (`build`); tests `ErrorContractApiTest`, `OpenApiDocumentationTest` |

## 21. PostgreSQL with Spring JDBC `JdbcClient` and Flyway

| | |
| --- | --- |
| **Problem** | Everything was in memory: a restart lost bookings, history and idempotency keys (a client retrying a lost booking simply created it again), and two instances could not share data or coordinate writes. These were the first limitations listed in the handover. |
| **Selected approach** | PostgreSQL, accessed with Spring's `JdbcClient` and plain SQL. The three repositories were rewritten behind the same method names (`findAll`, `findById`, `findByCabinId`, `save`, `deleteById`, `append`, `findByBookingId`), plus `lockById` for row locks; the domain classes stay immutable, and repositories map rows to them with a `RowMapper`. Flyway applies `src/main/resources/db/migration` at start-up: tables `cabin`, `booking` (with the exclusion constraint, decision 4, and `check_out > check_in`), `booking_event` (decision 8) and `idempotency_key` (decision 7), with identity ids. The URL and username are in `application.properties`; the password is kept out of the repository in the git-ignored `config/application.properties` (a location Spring Boot reads automatically), and on any other machine all three are set with `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD`. The tests use their own database, `kakum_lodge_test`. |
| **Alternatives considered** | JPA/Hibernate (would need mutable entities with no-argument constructors, or a second set of entity classes mapped to the immutable model; brings lazy loading, dirty checking and a cache to reason about, while the locks and the exclusion constraint are plain SQL anyway); H2 or another embedded database (no exclusion constraints or advisory locks, and tests would not run against the real engine); keeping memory and adding file snapshots (no multi-instance safety). |
| **Reason** | `JdbcClient` keeps the existing immutable model and repository API, so services and their tests barely changed, and every SQL statement that matters for correctness (`FOR UPDATE`, the advisory lock, the constraint) is visible in the code. PostgreSQL provides the exclusion constraint and advisory locks the design relies on. Flyway makes the schema versioned and reproducible. |
| **Trade-offs** | A database server is now needed to run the application and the tests. SQL and row mapping are written by hand. Schema changes need a new migration. Each developer creates the local password file by hand (a pre-commit secret scan blocks committing credentials). |
| **Files** | `repository/*.java`, `src/main/resources/db/migration/V1__create_schema.sql`, `src/main/resources/application.properties`, `src/test/resources/config/application.properties`, `pom.xml`; tests `BookingRepositoryTest`, `CabinRepositoryTest`, `BookingHistoryRepositoryTest` |

## 22. Seed data with a start-up mode

| | |
| --- | --- |
| **Problem** | With durable storage, loading the demo data on every start would duplicate it, but the tests still need the same known starting point (cabins 1–3, bookings 1–2) before every test. |
| **Selected approach** | `SeedData` reads `lodge.seed.mode`. `if-empty` (default) loads the seed only when there are no cabins, inside a transaction holding `LOCK TABLE cabin IN EXCLUSIVE MODE`, so instances starting together seed once. `none` loads nothing. The application has no mode that wipes data: the tests' `support/ResetDatabaseListener` truncates all four tables, restarts the ids and calls `SeedData.load` before every Spring test method, only where the test-only property `lodge.test.reset-database=true` is set. It first takes a PostgreSQL advisory lock that the test run holds until it ends, so two test runs (say, Maven and the IDE) take turns instead of wiping each other's data. |
| **Alternatives considered** | Seed rows in a Flyway migration (would also load demo data into a real database, and tests could not reset to it); `@DirtiesContext` alone for test isolation (a new context does not clear a database); deleting test data per test (each test would have to know what it created). |
| **Reason** | Restarts keep real data; tests get a fresh, known state cheaply. |
| **Trade-offs** | Resetting before every Spring test method adds to the suite's run time, and a second test run waits for the first to finish. |
| **Files** | `config/SeedData.java`, `src/main/resources/seed-data.json`, `src/test/java/com/kakum/lodge/support/ResetDatabaseListener.java`, `src/test/resources/META-INF/spring.factories`; test `SeedDataTest` |

## 23. URL path versioning: `/api/v1`

| | |
| --- | --- |
| **Problem** | The API had no version, so a future incompatible change could only break existing clients or be avoided. |
| **Selected approach** | Every endpoint is under `/api/v1` (`/api/v1/cabins`, `/api/v1/cabins/available`, `/api/v1/bookings`), set in each controller's `@RequestMapping`. The unversioned `/api/...` paths were removed and now return 404. The OpenAPI info version is 1.2.0, and the committed `docs/openapi.json` lists only the v1 paths. An incompatible change will get `/api/v2`, with `/api/v1` kept working alongside it. The original lab tests `CabinApiTest` and `BookingApiTest` called the unversioned paths; at the project owner's explicit decision, their URLs (and only their URLs) were changed to `/api/v1`. |
| **Alternatives considered** | Keeping the unversioned paths as aliases of v1 (would have left the original tests untouched, but gives two names for every resource, and an unversioned path would later have to choose between v1 and v2); a version in a header or media type (`Accept: application/vnd.kakum.v1+json`: invisible in URLs and logs, harder to try with curl or Swagger UI, and the API is JSON-only by design, decision 20); a query parameter (easy to forget, mixes with real parameters). |
| **Reason** | A path version is visible in every request, log line and OpenAPI path, needs no client configuration, and lets two versions run side by side. |
| **Trade-offs** | A breaking change for existing clients: every URL changed. The original tests are no longer byte-for-byte the lab's originals; the change is limited to the paths, and their assertions are unchanged. |
| **Files** | `controller/*.java`, `config/OpenApiConfig.java`, `docs/openapi.json`; tests `ApiVersioningTest`, `CabinApiTest`, `BookingApiTest`, `OpenApiSnapshotTest` |

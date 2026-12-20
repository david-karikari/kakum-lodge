# Implementation Decisions

The decisions that shaped the Kakum Lodge Cabins API, in the order a reviewer is likely to ask about them. Each one names the problem, what was built, what else was considered, and the trade-off accepted. The Phase 1 decision IDs (Q-1 … Q-12, see [API_DESIGN.md §13](API_DESIGN.md)) are given where they apply.

All paths are relative to `src/main/java/com/kakum/lodge/` unless they start with `src/` or `docs/`.

## Decisions at a glance

| # | Question | Decision | Why, in one line |
| --- | --- | --- | --- |
| 1 | When do two stays overlap? | Half-open `[checkIn, checkOut)` | The check-out day is free, so back-to-back stays are allowed |
| 2 | What does an update compare against? | Active bookings, excluding itself | A booking never conflicts with its own dates |
| 3 | How are errors reported? | Typed exceptions → one `ApiError` body for every error, including 405/415/404/500 | One shape for clients to parse; status codes say what kind of error |
| 4 | How is double-booking prevented under concurrency? | One lock per cabin around check-then-write | Different cabins are booked in parallel |
| 5 | How is deadlock avoided? | Locks taken in ascending cabin id order | A fixed order cannot form a cycle |
| 6 | What if a booking moves while being updated? | Read, lock, re-check, retry (max 10) → 409 | Always work under the right cabin's lock |
| 7 | How is creation made retry-safe? | Client `Idempotency-Key`; replay the original 201; 409 on reuse with another body; stored only on success | Only the client knows whether two identical requests are one retry |
| 8 | Where is history kept? | Separate append-only store with immutable snapshots | Existing reads stay unchanged; disputes can be reconstructed |
| 9 | What if history cannot be written? | Undo the change and report the error | Never report success without a history record |
| 10 | How is a stay priced? | Per night through a `NightlyRatePolicy`, stored on the booking | Seasonal pricing is a new policy class; agreed prices never move |
| 11 | How long may a stay be? | At most 365 nights, checked before locking | Pricing work stays bounded and locks stay short |
| 12 | Capacity and deleting cabins | Guests ≤ `sleeps`; no delete or shrink below existing bookings (409) | Stored bookings always satisfy the rules |
| 13 | What crosses the HTTP boundary? | DTOs only | The contract is independent of the domain classes |
| 14 | Where does time come from? | Injected `Clock` | Expiry and timestamps are testable |
| 15 | How much abstraction? | Concrete classes, plus one interface where a second use is already announced (pricing); one error log line for unexpected exceptions | No interfaces or frameworks without a known second use |
| 16 | How is the project built? | Maven wrapper; baseline commit first | Builds with only a JDK; changes are reviewable |
| 17 | Past check-in dates? | Still accepted (deferred) | The unchangeable original test uses fixed 2027 dates |
| 18 | Improvement beyond the brief | Availability search with price quotes | Answers the desk's real question with the booking's own rules |
| 19 | How much input is accepted? | Names ≤ 100; phone ≤ 30 characters of digits and separators; rates > 0 in whole cents, always shown with 2 decimals; every missing field reported at once | Bounded storage, no free text, correct money; 400 names the field |
| 20 | Which content types? | `application/json` only, declared on every endpoint | The documented contract is the only accepted one |

---

## 1. Half-open stays for overlap detection

| | |
| --- | --- |
| **Problem** | Two bookings of the same cabin must never share a night (requirement 1), but a guest leaving on the 23rd must not block a guest arriving on the 23rd. |
| **Selected approach** | A stay is the half-open interval `[checkIn, checkOut)`. Two stays overlap if and only if `existing.checkIn < new.checkOut && new.checkIn < existing.checkOut`. Implemented once in `Booking.overlaps(LocalDate, LocalDate)` and used by `BookingService.ensureNoOverlap`. |
| **Alternatives considered** | Closed intervals `[checkIn, checkOut]` (would reject back-to-back stays); comparing every night in both stays (correct but slower and more code). |
| **Reason** | The two-comparison formula is the standard, symmetric test for half-open intervals, covers every case (inside, containing, partial either side, identical) and matches how hotels count nights. |
| **Trade-offs** | None material. The rule must be applied under the cabin lock to be safe (decision 4). |
| **Files** | `model/Booking.java` (`overlaps`), `service/BookingService.java` (`ensureNoOverlap`), `src/test/java/com/kakum/lodge/model/BookingOverlapTest.java` |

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
| **Selected approach** | The service throws `NotFoundException` (404), `BadRequestException` (400, with an optional `fields` map) and `ConflictException` (409). `GlobalExceptionHandler` maps them, plus Bean Validation, malformed JSON, path/query type errors and missing query parameters, to the unchanged `ApiError {timestamp, status, error, message, fields}` body. Framework errors use it too: 405 (keeping the `Allow` header), 415 (keeping `Accept`), unknown URLs (404), other framework errors with their own status, and any unexpected exception as a generic 500. The Phase 2 brief first left 405/415 on Spring's default body; the final marking review showed that clients then had to parse two shapes, so they were brought into `ApiError`. |
| **Alternatives considered** | `ResponseStatusException` from the service (ties the service to HTTP); RFC 7807 `ProblemDetail` (would change the existing error contract). |
| **Reason** | One error shape for every rule the API owns, without breaking clients that already parse `ApiError`. |
| **Trade-offs** | The catch-all logs the unexpected exception with its stack trace (the only application log line) and returns a generic message, so the client learns nothing internal and the operator still sees the cause. Because the handlers return `ResponseEntity` without `@ResponseStatus`, springdoc does not add 405/415/500 to every operation in OpenAPI. |
| **Files** | `exception/*.java`, `web/GlobalExceptionHandler.java`, `src/test/java/com/kakum/lodge/api/ErrorContractApiTest.java`, `UnexpectedErrorApiTest.java` |

## 4. Per-cabin locks for check-then-write (Q-10)

| | |
| --- | --- |
| **Problem** | "Check the calendar, then save" is two steps. Two concurrent requests for the same nights could both pass the check and both save. |
| **Selected approach** | `CabinLockRegistry` keeps one `ReentrantLock` per cabin in a `ConcurrentHashMap` (`computeIfAbsent`). Every write that reads or changes a cabin's calendar or rate runs inside `withCabinLock`/`withCabinLocks`: booking create (target cabin), update (current and target cabin), cancel (current cabin), cabin update and cabin delete. Reads take no lock. |
| **Alternatives considered** | One global lock (Q-10 alternative: simpler, but serialises every cabin); `synchronized` on the service (same as global); optimistic versioning with retry (needs a version field on every booking and a retry loop on every write); a database unique constraint (no database). |
| **Reason** | Meets the requirement that different cabins can be booked in parallel while making each cabin's check-and-write atomic. `ReentrantLock` lets several locks be held in a chosen order and released in `finally`. |
| **Trade-offs** | JVM-local only: two application instances would not coordinate. Lock objects are never removed (removing one while another thread is about to use it would break mutual exclusion); the map is bounded by the number of cabins because locks are only requested for cabins that exist. |
| **Files** | `concurrency/CabinLockRegistry.java`, `service/BookingService.java`, `service/CabinService.java`, `src/test/java/com/kakum/lodge/concurrency/CabinLockRegistryTest.java`, `src/test/java/com/kakum/lodge/service/BookingConcurrencyTest.java` |

## 5. Ascending lock order to prevent deadlock

| | |
| --- | --- |
| **Problem** | Moving a booking from cabin 1 to cabin 3 needs both locks. If another request moves a booking from 3 to 1 and each takes "its" cabin first, they wait for each other forever. |
| **Selected approach** | `withCabinLocks` sorts the distinct cabin ids ascending, locks them in that order, and unlocks only the locks it acquired, in reverse order, in `finally`. The idempotency stripe lock (decision 7) is always taken *before* any cabin lock. |
| **Alternatives considered** | `tryLock` with timeout and back-off (more code, and a timeout is a guess); a global lock for multi-cabin moves only (two lock regimes to reason about). |
| **Reason** | A single global order makes a wait cycle impossible. |
| **Trade-offs** | Every caller must go through `withCabinLocks`; nothing else takes cabin locks. |
| **Files** | `concurrency/CabinLockRegistry.java`; tests `CabinLockRegistryTest.oppositeRequestOrdersDoNotDeadlock`, `BookingConcurrencyTest.oppositeCabinMovesDoNotDeadlockAndKeepCalendarsConsistent` |

## 6. Read-lock-recheck-retry for update and cancel

| | |
| --- | --- |
| **Problem** | To lock the right cabin for an update or cancel, the service must first read which cabin the booking is in, without a lock. Another request may move the booking before the lock is acquired. |
| **Selected approach** | `BookingLocks.forExistingBooking`: read the cabin, lock it (and the target cabin), read again under the lock. If the booking moved, release and retry; after `MAX_LOCK_ATTEMPTS` (10) give up with `409 "… please retry"`. If the booking was cancelled meanwhile, the re-read gives 404. |
| **Alternatives considered** | Lock every cabin for every update (serialises everything); keep a booking→lock map (a second structure to keep consistent). |
| **Reason** | Correct with the per-cabin design, cheap in the normal case (one attempt). |
| **Trade-offs** | Under extreme, repeated moves of one booking a request can get 409 and must retry. |
| **Files** | `service/BookingLocks.java` (`forExistingBooking`, `MAX_LOCK_ATTEMPTS`); tests `src/test/java/com/kakum/lodge/service/LockRetryTest.java` (deterministic retry and exhaustion), `BookingLocksTest` (which locks each write takes), `BookingConcurrencyTest.cancellationRacingWithACabinChangeNeverResurrectsTheBooking` |

## 7. Idempotency-Key with per-key coordination, stored only on success (Q-2, Q-3)

| | |
| --- | --- |
| **Problem** | A network retry of `POST /api/bookings` created a second booking (requirement 2). |
| **Selected approach** | Optional `Idempotency-Key` header (1–255 characters, not blank). `IdempotencyRegistry.createOnce` takes a striped per-key lock (64 `ReentrantLock`s chosen by key hash), evicts expired entries, and then: no entry → create the booking and store `(request, response, storedAt)`; equal request (record equality) → replay the stored response with `Idempotent-Replayed: true`; different request → 409. A failed creation stores nothing. Entries expire after `lodge.idempotency.ttl` (default `PT24H`), measured with the injected `Clock`; a non-positive TTL stops start-up. |
| **Alternatives considered** | Phase 1 Q-2 recommended an immediate 409 "in progress" for a concurrent duplicate; the Phase 2 brief chose waiting instead, so duplicates now wait and replay (recorded in the API_DESIGN appendix). Deduplicating by request content without a key (would block genuine identical bookings). A lock per key in a map (unbounded lock objects). |
| **Reason** | Retries are safe without the client seeing a spurious error; memory for locks is fixed. |
| **Trade-offs** | In memory: keys are lost on restart (together with the bookings, so a retry simply recreates the lost booking; with durable bookings but in-memory keys, a retry after restart would create a duplicate) and are not shared between instances. Unrelated keys sharing a stripe briefly wait for each other. Each keyed POST scans the registry for expired entries (cheap at front-desk volumes). The registry holds the guest's name and phone for the TTL. Keys are global, not per client (there is no authentication): two clients choosing the same key would see a replay or a 409, so the OpenAPI description and README tell clients to use a fresh UUID per booking attempt. |
| **Files** | `service/IdempotencyRegistry.java`, `service/BookingCreation.java`, `controller/BookingController.java` (`create`); tests `IdempotencyRegistryTest`, `BookingIdempotencyApiTest`, `HttpConcurrencyRestAssuredTest` |

## 8. Separate append-only history store with immutable snapshots (Q-1, Q-6)

| | |
| --- | --- |
| **Problem** | Cancelling erased a booking and updates overwrote previous values (requirement 3). |
| **Selected approach** | `BookingHistoryRepository` appends a `BookingEvent(eventId, bookingId, type, occurredAt, before, after)` for every CREATED, UPDATED and CANCELLED. `before`/`after` are the immutable `Booking` objects themselves. Each booking's events are an immutable list, replaced as a whole. Appends take one lock, so the event id is assigned and the event stored as a single step: ids are unique and follow the order events were recorded across all bookings. Reads take no lock. Exposed read-only at `GET /api/bookings/{id}/history` (Q-1). Seeded bookings start with an empty history (Q-6). Responses mask the phone to its last 4 characters, because history is readable without authentication and keeps cancelled bookings. |
| **Alternatives considered** | A status column on bookings (soft delete; changes existing endpoints); event sourcing (rebuild bookings from events: far more than needed). |
| **Reason** | Existing endpoints keep their exact behaviour; history is complete and cannot be edited (no update or delete method exists). |
| **Trade-offs** | History grows for the life of the process and keeps personal data. |
| **Files** | `repository/BookingHistoryRepository.java`, `model/BookingEvent.java`, `model/BookingEventType.java`, `dto/BookingEventResponse.java`; tests `BookingHistoryRepositoryTest`, `BookingServiceTest$History`, `BookingHistoryAndPricingApiTest` |

## 9. History written under the same lock, with best-effort undo

| | |
| --- | --- |
| **Problem** | Without a database transaction, the booking write and its history event could disagree if one of them fails. |
| **Selected approach** | Create/update: save, then append the event; if the append throws, `recordOrUndo` reverts the write and rethrows (if the undo also fails, its exception is attached with `addSuppressed`). Cancel: append CANCELLED first, then delete. All of it runs under the cabin lock. |
| **Alternatives considered** | Writing history asynchronously (could lose events); ignoring append failures (would report success without history). |
| **Reason** | A caller never receives success for a change that has no history event. |
| **Trade-offs** | Not a transaction: reads are lock-free, so a reader can briefly see a change that is then undone. Realistically only an `OutOfMemoryError` makes an in-memory append fail. |
| **Files** | `service/BookingService.java` (`recordOrUndo`, `delete`); tests `BookingServiceTest$History.ifHistoryCannotBeRecordedTheWriteIsUndoneAndTheErrorPropagates`, `BookingServiceTest$Compensation` |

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
| **Problem** | The Phase 3 review found that an unbounded stay was priced night by night *under the cabin lock*: a year-100000 check-out held the lock for 4.3 s; a far larger one was saved but returned 500 and broke `GET /api/bookings`. |
| **Selected approach** | `StayDates.MAX_NIGHTS = 365`; `checkRequest` rejects longer stays with `400 "Stay is too long"`, `fields.checkOut`, before any lock is taken. |
| **Alternatives considered** | Pricing outside the lock (the cabin's rate could change between pricing and saving); capping only the year (a typo like 2207 would still be accepted). |
| **Reason** | Removes the denial-of-service and overflow in one small rule; real lodge stays are far shorter. |
| **Trade-offs** | Stays longer than a year must be split. The limit is a constant, not configuration. |
| **Files** | `service/StayDates.java` (`MAX_NIGHTS`, `check`), `service/BookingService.java` (`checkRequest`); tests `BookingServiceTest$StayLength`, `BookingRulesApiTest.aStayLongerThan365NightsIs400AndIsNotStored` |

## 12. Capacity and cabin deletion rules (Q-4, Q-5)

| | |
| --- | --- |
| **Problem** | Guests were never checked against `sleeps`; deleting a cabin orphaned its bookings. |
| **Selected approach** | More guests than `sleeps` → `400`, `fields.guests` (checked under the cabin lock against the current cabin). Deleting a cabin that still has active bookings → `409`. Lowering a cabin's `sleeps` below the largest party already booked into it → `409` (added after the final acceptance audit, AUD-1: otherwise those bookings broke the capacity rule and could no longer be edited). The check runs under the same cabin lock as booking writes, so a capacity cut and a large booking can't both succeed. |
| **Alternatives considered** | Leaving both as they were; cascading cancellation of the cabin's bookings. |
| **Reason** | Approved in Phase 1; both prevent invalid data with a clear status. |
| **Trade-offs** | Visible behaviour changes, listed in the README. |
| **Files** | `service/BookingService.java` (`checkCapacity`), `service/CabinService.java` (`update`, `delete`); tests `BookingServiceTest$Capacity`, `BookingRulesApiTest`, `BookingConcurrencyTest.aCapacityCutRacingWithALargeBookingNeverLeavesTheCabinOverbooked` |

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
| **Selected approach** | Concrete classes with constructor injection. Each new class has one job (`CabinLockRegistry`, `BookingLocks`, `IdempotencyRegistry`, `BookingPriceCalculator`, `BookingHistoryRepository`). `BookingLocks` was split out of `BookingService` after the final review, so the service states the booking rules and `BookingLocks` decides which cabin locks a write needs and retries when a booking moves. No dependencies were added (REST Assured was already in the POM and is now used). Logging is limited to one ERROR line, with stack trace, for an unexpected exception (`GlobalExceptionHandler.unexpected`): business errors are returned to the caller as 4xx, and wider logging would risk writing guest names, phone numbers or idempotency keys to logs. |
| **Alternatives considered** | Interfaces for every service and repository; Spring Retry for the lock retry; structured logging. |
| **Reason** | Each would add code without a second implementation or a current need. Pricing is the exception: the business has announced seasonal rates, so `NightlyRatePolicy` has a known second implementation (decision 10). Tests substitute components by subclassing where needed (`ServiceFixture`). |
| **Trade-offs** | Swapping in a database later means changing the repositories; there is no interface seam yet. Operators see no log line for a 409 caused by retry exhaustion. |
| **Files** | whole `src/main` |

## 16. Toolchain: Maven wrapper and Git baseline (Q-12)

| | |
| --- | --- |
| **Problem** | No Maven on `PATH`, no wrapper, and no version control at the start. |
| **Selected approach** | A Git baseline commit before any change (`7faa23c`), focused commits per change. A script-only Maven wrapper (`mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, Maven 3.10.1) was added in Phase 4. `.gitattributes` keeps `mvnw` with LF and `*.cmd` with CRLF line endings. |
| **Alternatives considered** | Requiring a local Maven install. |
| **Reason** | Anyone with JDK 21 can build with `./mvnw test`. |
| **Trade-offs** | The first wrapper run downloads Maven 3.10.1 from Maven Central. |
| **Files** | `mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, `.gitattributes` |

## 17. Past check-in dates are still accepted (Q-9, deferred)

| | |
| --- | --- |
| **Problem** | Phase 0 found past check-in dates are accepted. |
| **Selected approach** | Not changed. The original, unchangeable test `BookingApiTest.createsABooking` books fixed dates in January 2027; a "no past dates" rule would make it fail after that date. |
| **Alternatives considered** | `@FutureOrPresent` on `checkIn`. |
| **Reason** | Preserving the existing tests is a hard requirement. |
| **Trade-offs** | The front desk can book dates that have passed. Revisit together with test dates controlled by the injected `Clock`. |
| **Files** | `dto/BookingRequest.java`, `src/test/java/com/kakum/lodge/BookingApiTest.java` |

## 18. Availability search as the improvement beyond the brief

| | |
| --- | --- |
| **Problem** | To find a free cabin for a caller's dates and party size, the front desk had to try bookings one cabin at a time until one did not return `409`, and could not quote a price before a booking existed. |
| **Selected approach** | `GET /api/cabins/available?checkIn=&checkOut=&guests=` (guests defaults to 1). `AvailabilityService` applies the booking's own date checks (`StayDates.check`, a small shared rule, so the messages match and neither service depends on the other), keeps cabins with `sleeps ≥ guests` and no active booking overlapping `[checkIn, checkOut)` (`Booking.overlaps`), quotes each with `BookingPriceCalculator.totalFor`, and sorts cheapest first, then by id. Missing or unreadable query parameters return `ApiError` with the parameter in `fields`. |
| **Alternatives considered** | Query parameters on `GET /api/cabins` (would change the response of an existing endpoint); a per-cabin calendar endpoint (answers "when is cabin 2 free", not the caller's question); taking cabin locks for a consistent multi-cabin view (slows bookings for no real gain, since the result can be stale a moment later anyway); a separate pricing rule for quotes (would drift from the booking price). |
| **Reason** | It removes trial-and-error bookings and gives the desk a price to quote, using exactly the rules that bookings use, so a quote is the price the booking gets and seasonal pricing reaches quotes with no extra work. |
| **Trade-offs** | A snapshot: a listed cabin can be booked by someone else before the client books it; the booking then returns the usual `409`. Lock-free reads can momentarily include a write that is being undone (see Limitations). Work is proportional to bookings × cabins, fine at lodge scale. `/api/cabins/available` is a literal path next to `/api/cabins/{id}`; Spring matches the literal first, and a test checks the existing cabin endpoints still work. |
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

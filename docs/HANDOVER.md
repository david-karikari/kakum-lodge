# Project Handover — Kakum Lodge Cabins API

## 1. Purpose

The REST API that Kakum Lodge's front desk uses to manage cabins and bookings. The starter project already listed, created, changed and removed cabins and bookings. This work added the lab's booking rules without breaking the existing endpoints:

1. No two bookings of the same cabin may share a night.
2. Retrying a booking request (network retry) must not create a second booking.
3. Booking changes and cancellations are preserved as history.
4. Each booking has an agreed price, computed so that seasonal pricing can be added without a redesign.
5. Existing endpoints, fields and success statuses keep working.
6. Errors use appropriate HTTP statuses and one consistent error body.

## 2. Architecture overview

A layered Spring Boot 4.1 application (Java 21, Spring Web MVC, Bean Validation, springdoc-openapi). All data is held in memory.

```
HTTP ─▶ controller ─▶ service ─────────────▶ repository (in-memory maps)
        (DTOs,        (rules, locking,        BookingRepository, CabinRepository,
        status        idempotency, pricing,   BookingHistoryRepository
        codes)        history)
          │               │
          │               ├─▶ service.BookingLocks           (which cabin locks a write needs, recheck-retry)
          │               │     └─▶ concurrency.CabinLockRegistry (one lock per cabin, ascending order)
          │               ├─▶ service.IdempotencyRegistry      (Idempotency-Key store)
          │               └─▶ service.BookingPriceCalculator   (per-night pricing)
          ▼
   web.GlobalExceptionHandler ─▶ ApiError {timestamp, status, error, message, fields}
```

Reads take no locks: domain objects are immutable and stored in `ConcurrentHashMap`s. Every write that depends on a cabin's calendar or rate runs under that cabin's lock.

## 3. Packages and responsibilities

All under `src/main/java/com/kakum/lodge/`.

| Package | Responsibility | Classes |
| --- | --- | --- |
| (root) | Application entry point | `LodgeApiApplication` |
| `controller` | HTTP mapping, status codes, headers, OpenAPI annotations. No business rules. | `BookingController`, `CabinController`, `AvailabilityController` |
| `dto` | Request/response records exposed by the API | `BookingRequest`, `BookingResponse`, `BookingEventResponse`, `CabinRequest`, `CabinResponse`, `CabinAvailabilityResponse` |
| `service` | Business rules and their coordination | `BookingService`, `CabinService`, `AvailabilityService`, `BookingPriceCalculator`, `NightlyRatePolicy`, `FlatNightlyRate`, `IdempotencyRegistry`, `BookingCreation` |
| `mapper` | Entity → response DTO conversion | `BookingMapper` (including phone masking for history), `CabinMapper` |
| `concurrency` | Per-cabin locking with deadlock-free ordering | `CabinLockRegistry` |
| `model` | Immutable domain objects | `Booking`, `Cabin`, `BookingEvent`, `BookingEventType` |
| `repository` | In-memory storage | `BookingRepository` (active bookings), `CabinRepository`, `BookingHistoryRepository` (append-only) |
| `exception` | Typed business errors | `NotFoundException` (404), `BadRequestException` (400, optional `fields`), `ConflictException` (409) |
| `web` | Error body and error mapping | `ApiError`, `GlobalExceptionHandler` |
| `config` | Beans, API metadata and seed data | `ClockConfig` (`Clock.systemUTC()`), `OpenApiConfig`, `SeedData` (loads `src/main/resources/seed-data.json` at start-up) |

## 4. Important classes

| Class | What to know |
| --- | --- |
| `service/BookingService` | The heart of the rules. `create`, `update`, `delete` (cancel), `history`. Lock-free pre-checks in `checkRequest` (cabin exists → 404, check-out after check-in and ≤ 365 nights → 400). Under the cabin lock (taken through `BookingLocks`): capacity, overlap, price, save, history. `recordOrUndo` reverts a write if its history event cannot be recorded. |
| `service/BookingLocks` | `forNewBooking(cabinId, write)` locks the booking's cabin. `forExistingBooking(id, targetCabinId, write)` implements read-lock-recheck-retry for update and cancel: lock the current (and target) cabin, re-read, retry if the booking moved, at most `MAX_LOCK_ATTEMPTS = 10` times, then 409. |
| `concurrency/CabinLockRegistry` | `withCabinLocks(ids, action)`: locks distinct cabin ids in ascending order, runs the action, unlocks in reverse in `finally`. Lock objects are never removed. |
| `service/IdempotencyRegistry` | `createOnce(key, request, creator)`: striped per-key lock (64 stripes); replays the stored response for an equal request, 409 for a different one, stores only successful creations; entries expire after `lodge.idempotency.ttl`. |
| `service/BookingPriceCalculator` | `totalFor(cabin, in, out)`: sums `NightlyRatePolicy.rateFor(cabin, night)` per night, `BigDecimal`, 2 decimals `HALF_UP`. Today's policy is `FlatNightlyRate`; seasonal pricing is a new `NightlyRatePolicy` bean. |
| `repository/BookingHistoryRepository` | `append` (atomic, immutable per-booking list, global increasing `eventId`) and `findByBookingId`. No update or delete. |
| `service/CabinService` | Cabin CRUD. `update` takes the cabin lock (rate changes coordinate with pricing) and returns 409 if `sleeps` would drop below an existing booking's guests; `delete` returns 409 while the cabin has active bookings. |
| `service/StayDates` | `check(in, out)`: check-out after check-in, at most `MAX_NIGHTS = 365` nights (400). Shared by bookings and availability search. |
| `config/SeedData` | Loads the demo cabins and bookings from `seed-data.json` at start-up; seeded bookings are priced with `BookingPriceCalculator`. Repositories start empty. |
| `service/AvailabilityService` | `findAvailable(in, out, guests)`: the same date checks as a booking (`StayDates.check`), then the cabins that sleep enough guests and have no overlapping booking, priced with `BookingPriceCalculator`, cheapest first. Read-only and lock-free (a snapshot). |
| `web/GlobalExceptionHandler` | Maps the three business exceptions, Bean Validation, malformed JSON, path/query type errors and missing query parameters to `ApiError`, and also 405 (with `Allow`), 415 (with `Accept`), 406, unknown URLs (404) and unexpected exceptions (generic 500, logged with the stack trace). |

## 5. API endpoints

| Method | Path | Success | Errors |
| --- | --- | --- | --- |
| GET | `/api/cabins` | 200 | — |
| GET | `/api/cabins/available?checkIn=&checkOut=&guests=` | 200 (list, may be empty) | 400 (missing/invalid parameter, bad dates, > 365 nights, guests < 1) |
| GET | `/api/cabins/{id}` | 200 | 400 (bad id), 404 |
| POST | `/api/cabins` | 201 + `Location` | 400 |
| PUT | `/api/cabins/{id}` | 200 | 400, 404, 409 (`sleeps` below an existing booking's guests) |
| DELETE | `/api/cabins/{id}` | 204 | 400, 404, 409 (has active bookings) |
| GET | `/api/bookings?cabinId=` | 200 | 400 (bad cabinId) |
| GET | `/api/bookings/{id}` | 200 | 400, 404 (unknown or cancelled) |
| POST | `/api/bookings` (optional `Idempotency-Key`) | 201 + `Location` (+ `Idempotent-Replayed: true` on a replay) | 400, 404 (cabin), 409 (overlap, key reused with a different body) |
| PUT | `/api/bookings/{id}` | 200 | 400, 404, 409 (overlap, retry exhausted) |
| DELETE | `/api/bookings/{id}` | 204 | 400, 404, 409 (retry exhausted) |
| GET | `/api/bookings/{id}/history` | 200 | 400, 404 (id never existed) |

`BookingResponse` = the original seven fields (`id, cabinId, checkIn, checkOut, guests, guestName, phone`) plus `nights` and `totalPrice`. Full schemas: Swagger UI at `/swagger-ui.html`, or the committed [openapi.json](openapi.json).

## 6. Business rules

| Rule | Behaviour |
| --- | --- |
| Overlap | Stays are `[checkIn, checkOut)`. Overlap iff `a.checkIn < b.checkOut && b.checkIn < a.checkOut`. Back-to-back stays are allowed. An overlap is 409, and a rejected update leaves the booking unchanged. |
| Dates | `checkOut` must be after `checkIn` (400), and the stay may be at most 365 nights (400, `fields.checkOut`). Past dates are accepted (deferred, see §9). |
| Capacity | `guests` ≥ 1 (Bean Validation) and ≤ the cabin's `sleeps` (400, `fields.guests`). |
| Input limits | `guestName` and cabin `name` at most 100 characters, `phone` at most 30 characters of digits, spaces and `+ ( ) - . /`, `nightlyRate` greater than 0, stored and returned with 2 decimals, at most 2 decimal places (400, field named). |
| Idempotency | Optional `Idempotency-Key` (1–255 characters, not blank, otherwise 400). The same key and an equal body replay the original 201. The same key with a different body is 409. Failures don't use up the key. Keys are remembered for `lodge.idempotency.ttl`. Keys are global, not per client: clients should send a fresh UUID per booking attempt. |
| Pricing | `totalPrice` = the sum of the nightly rate for each night, fixed when the booking is made. A cabin rate change doesn't alter existing bookings. An update re-prices only when the cabin or dates change. |
| History | CREATED / UPDATED / CANCELLED events with before/after snapshots and a UTC timestamp, oldest first. They stay available after cancellation. Seeded bookings start with empty history. Failed or replayed requests record nothing. Responses mask the phone to its last 4 characters. Event ids increase in recording order across all bookings (one append lock). |
| Cabins | A cabin with active bookings can't be deleted (409). Its `sleeps` can't be lowered below the guests of an existing booking (409), so stored bookings always satisfy the capacity rule. |
| Availability | `GET /api/cabins/available` lists cabins with `sleeps` ≥ `guests` (default 1) and no booking overlapping the stay, cheapest first, each with `nights` and the `totalPrice` a booking would get now. A snapshot: booking a listed cabin can still return 409 if someone else got there first. |
| Media types | Requests and responses are `application/json` only (415 for another body type, 406 when only another response type is accepted). |
| Errors | Every error, including 405, 406, 415, unknown URLs and unexpected 500s, uses `ApiError {timestamp, status, error, message, fields}`. A 500 never includes internal details. Conflict messages name the cabin and dates, never another guest's details. |

## 7. Configuration

| Property | Default | Notes |
| --- | --- | --- |
| `server.port` | `8080` | |
| `springdoc.swagger-ui.path` | `/swagger-ui.html` | |
| `lodge.idempotency.ttl` | `PT24H` | Not set in `application.properties`; the default is in `IdempotencyRegistry`. It must be positive, or startup fails. |

Constants in code: `StayDates.MAX_NIGHTS = 365`, `BookingLocks.MAX_LOCK_ATTEMPTS = 10`, `IdempotencyRegistry.MAX_KEY_LENGTH = 255`, 64 idempotency lock stripes.

## 8. Running and testing

```bash
./mvnw spring-boot:run      # http://localhost:8080, Swagger UI at /swagger-ui.html
./mvnw test                 # 180 tests
```

These need JDK 21 in `JAVA_HOME`. On Windows, use `mvnw.cmd`. Details, single-test commands and example requests are in [TESTING_GUIDE.md](TESTING_GUIDE.md).

## 9. Known limitations

- **In memory only.** Cabins, bookings, history and idempotency keys are lost on restart, and seed data comes back. A booking confirmed before a restart is gone afterwards; a client retrying it with the same key simply creates it again.
- **Single JVM.** Locks and the idempotency registry live in one process. Running two instances would allow overlapping and duplicate bookings.
- **Not transactional.** A booking write and its history event are kept consistent under the cabin lock, with best-effort undo. Because reads take no lock, a reader can briefly see a change that is then undone.
- **No authentication or authorisation.** Any caller can read every booking (guest name and full phone number) and its history (guest name, phone masked to the last 4 digits). Ids are sequential. This is the main risk before real use.
- **Personal data retention.** History keeps name and phone in every snapshot for the life of the process (the phone is masked only in responses). The idempotency registry keeps them for the TTL.
- **Past check-in dates are accepted.** This is deferred (Q-9), because the unchangeable original test books fixed January 2027 dates.
- **Stays longer than 365 nights** must be split.
- **Minimal logging.** Only unexpected exceptions are logged (ERROR, with stack trace). A 409 caused by lock-retry exhaustion is not logged.
- **Scale.** `findByCabinId` sorts all bookings, and each keyed POST scans the idempotency registry for expired keys. Both are fine for a lodge, but would need indexes at large volume.

## 10. Future improvements

In rough order of value:

1. **Persistence**: a database with a unique/exclusion constraint or row locks per cabin. This replaces the JVM locks and makes history and keys durable and multi-instance safe. Store idempotency keys in the same transaction as the booking.
2. **Authentication and authorisation** for the front desk, and restricted access to history.
3. **Personal data policy**: retention or masking of history snapshots.
4. **Reject past check-in dates**, once the original test can use dates controlled by the injected `Clock`.
5. **Seasonal pricing**: add a `NightlyRatePolicy` that reads a rate table and register it instead of `FlatNightlyRate`.
6. **Operational logging and metrics** for conflicts, retry exhaustion and compensation, without personal data or keys.
7. **Performance**, only if volume grows: a per-cabin booking index and amortised idempotency eviction.

## 11. Repository notes

- Branch `main` is the submission branch. The history starts with a baseline commit (`7faa23c`), followed by one focused commit per change.
- Generated output (`target/`) and IDE folders (`.idea/`, `.vscode/`) are git-ignored.
- `docs/` holds:
  - [IMPLEMENTATION_DECISIONS.md](IMPLEMENTATION_DECISIONS.md): every design decision, starting with a one-page summary
  - [TESTING_GUIDE.md](TESTING_GUIDE.md): how to run and read the tests, and what they do not cover
  - [API_DESIGN.md](API_DESIGN.md): the original design and approved decisions, with appendices on later changes
  - [EXISTING_SYSTEM_ASSESSMENT.md](EXISTING_SYSTEM_ASSESSMENT.md): the review of the starter project

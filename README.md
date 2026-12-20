# Kakum Lodge: Cabins API

The REST API that Kakum Lodge's front desk uses to manage cabins and bookings, built for the
**Spring Web Fundamentals** applied lab. Read the lab brief alongside this repository.

## What this is

The working, layered Spring Boot API (Spring Boot 4.1, JDK 21) that Kakum Lodge's front
desk uses to list cabins and manage bookings: controller, service and repository
layers, request and response DTOs with validation, and a global error handler. It stores
data in memory.

On top of the starter project it adds the lab's booking rules, without changing the existing endpoints:

- **No overlapping stays.** Stays are `[checkIn, checkOut)`, so back-to-back stays are fine. A stay that
  shares a night with another booking of the same cabin is `409 Conflict`, and a rejected update changes nothing.
- **Retry-safe booking.** `POST /api/bookings` accepts an optional `Idempotency-Key` header (1-255 characters,
  e.g. a UUID). A retry with the same key and body returns the original `201` and `Location` with
  `Idempotent-Replayed: true` and creates nothing. The same key with a different body is `409`. Failed
  requests don't use up the key. Keys are kept for 24 hours (`lodge.idempotency.ttl`, must be positive).
- **Booking history.** Creation, updates and cancellation are recorded with before/after values at
  `GET /api/bookings/{id}/history`, including for cancelled bookings. Seeded bookings start with an empty history.
- **Agreed price.** Bookings include `nights` and `totalPrice` (each night at the cabin's rate when booked,
  `BigDecimal`). A rate change doesn't alter existing bookings. An update re-prices only if its cabin or dates
  change. Seasonal pricing needs a change to one method (`BookingPriceCalculator.nightlyRateFor`).
- **Validation.** Guests may not exceed the cabin's `sleeps` (`400`). A stay may be at most 365 nights (`400`).
  A cabin with active bookings can't be deleted (`409`), and its `sleeps` can't drop below the guests of an
  existing booking (`409`).
- **Concurrency.** Writes are coordinated with one lock per cabin, taken in a fixed order, so concurrent
  requests can't double-book a cabin and different cabins are booked in parallel.
- **Consistent errors.** Every `400`/`404`/`409` uses the `ApiError` body
  (`timestamp, status, error, message, fields`).

## Running it

Needs JDK 21 and Maven.
The included Maven wrapper downloads Maven 3.10.1 on first use, so only JDK 21 (in `JAVA_HOME`) is required.

```bash
./mvnw spring-boot:run      # starts the API on http://localhost:8080   (Windows: mvnw.cmd spring-boot:run)
./mvnw test                 # runs all 128 tests                         (Windows: mvnw.cmd test)
./mvnw test -Dtest=LockRetryTest     # one test class
```

The API description is at `http://localhost:8080/swagger-ui.html` (OpenAPI JSON at `/v3/api-docs`).

## The endpoints

| Method | Path | What it does |
| --- | --- | --- |
| GET | `/api/cabins` | List the cabins |
| GET | `/api/cabins/{id}` | Fetch one cabin |
| POST | `/api/cabins` | Add a cabin |
| PUT | `/api/cabins/{id}` | Change a cabin |
| DELETE | `/api/cabins/{id}` | Remove a cabin (`409` if it still has bookings) |
| GET | `/api/bookings` | List bookings (optional `?cabinId=`) |
| GET | `/api/bookings/{id}` | Fetch one booking |
| POST | `/api/bookings` | Make a booking (optional `Idempotency-Key`) |
| PUT | `/api/bookings/{id}` | Change a booking |
| DELETE | `/api/bookings/{id}` | Cancel a booking |
| GET | `/api/bookings/{id}/history` | Every change to a booking, oldest first (new) |

All existing paths, methods, success statuses, `Location` headers and response fields are unchanged. The
original tests (`BookingApiTest`, `CabinApiTest`) are untouched and pass.

## Limitations

Everything is held in memory and coordinated with JVM-local locks. Bookings, history and idempotency keys are
lost on restart, and none of the guarantees above hold across several application instances. History is
written under the same lock as the booking change and the change is reverted if recording fails, but this is
not a database transaction: for a moment, a reader may see a change that is then reverted. There is no
authentication, history keeps guest names and phone numbers, and past check-in dates are accepted.

## Documentation

| Document | Contents |
| --- | --- |
| [docs/HANDOVER.md](docs/HANDOVER.md) | Architecture, packages, business rules, configuration, limitations, future work |
| [docs/TESTING_GUIDE.md](docs/TESTING_GUIDE.md) | Prerequisites, running, all test commands, example requests and responses |
| [docs/IMPLEMENTATION_DECISIONS.md](docs/IMPLEMENTATION_DECISIONS.md) | Each design decision, alternatives and trade-offs |
| [docs/TECHNICAL_DEFENCE_GUIDE.md](docs/TECHNICAL_DEFENCE_GUIDE.md) | Plain-language explanations for the live review |
| [docs/FINAL_TECHNICAL_ASSESSMENT.md](docs/FINAL_TECHNICAL_ASSESSMENT.md) | Final compliance matrix, test evidence and verdict |
| [docs/API_DESIGN.md](docs/API_DESIGN.md) | Phase 1 design and approved decisions |
| [docs/EXISTING_SYSTEM_ASSESSMENT.md](docs/EXISTING_SYSTEM_ASSESSMENT.md), [docs/PHASE_3_INDEPENDENT_ASSESSMENT.md](docs/PHASE_3_INDEPENDENT_ASSESSMENT.md) | Phase 0 and Phase 3 assessments |

## What to hand in

See the lab brief. You will talk through your work in a live review.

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
  Keys are global, not per client, so use a fresh UUID for each booking attempt.
- **Booking history.** Creation, updates and cancellation are recorded with before/after values at
  `GET /api/bookings/{id}/history`, including for cancelled bookings. Seeded bookings start with an empty history.
  History shows phone numbers masked to their last 4 digits (`******4567`); the booking itself shows the full number.
- **Agreed price.** Bookings include `nights` and `totalPrice` (each night at the cabin's rate when booked,
  `BigDecimal`). A rate change doesn't alter existing bookings. An update re-prices only if its cabin or dates
  change. Seasonal pricing is a new `NightlyRatePolicy` implementation; the calculator and booking code do not change.
- **Validation.** Guests may not exceed the cabin's `sleeps` (`400`). A stay may be at most 365 nights (`400`).
  Guest and cabin names are at most 100 characters. Phone numbers are at most 30 characters of digits, spaces and
  `+ ( ) - . /`. Nightly rates must be greater than 0, in whole cents (`400`), and are always returned with two decimals
  (`800` → `800.00`). A request with missing fields gets one `400` naming every missing field.
  A cabin with active bookings can't be deleted (`409`), and its `sleeps` can't drop below the guests of an
  existing booking (`409`).
- **Concurrency.** Writes are coordinated with one lock per cabin, taken in a fixed order, so concurrent
  requests can't double-book a cabin and different cabins are booked in parallel.
- **JSON only.** Requests and responses are `application/json`; other body types get `415`, and asking for
  another response type gets `406`.
- **Consistent errors.** Every error uses the `ApiError` body (`timestamp, status, error, message, fields`):
  `400`/`404`/`409`, and also `405` (with `Allow`), `415` (with `Accept`), unknown URLs and unexpected `500`s,
  which never expose internal details.
- **Availability search (improvement beyond the brief).** `GET /api/cabins/available?checkIn=&checkOut=&guests=`
  lists the cabins that are free and big enough for a stay, cheapest first, each with the price the booking
  would get. See [Improvement beyond the brief](#improvement-beyond-the-brief).

## Running it

Needs JDK 21 and Maven.
The included Maven wrapper downloads Maven 3.10.1 on first use, so only JDK 21 (in `JAVA_HOME`) is required.

```bash
./mvnw spring-boot:run      # starts the API on http://localhost:8080   (Windows: mvnw.cmd spring-boot:run)
./mvnw test                 # runs all 180 tests                         (Windows: mvnw.cmd test)
./mvnw test -Dtest=LockRetryTest     # one test class
```

The API description is at `http://localhost:8080/swagger-ui.html` (OpenAPI JSON at `/v3/api-docs`). A committed
copy is in [docs/openapi.json](docs/openapi.json); `OpenApiSnapshotTest` fails if it drifts from the code
(refresh it with `./mvnw test -Dopenapi.snapshot.write=true`).

## The endpoints

| Method | Path | What it does |
| --- | --- | --- |
| GET | `/api/cabins` | List the cabins |
| GET | `/api/cabins/{id}` | Fetch one cabin |
| GET | `/api/cabins/available?checkIn=&checkOut=&guests=` | Free cabins for a stay with a price quote (new) |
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

## Design reasoning in brief

**Retry safety.** A client that times out on `POST /api/bookings` cannot know whether the booking was made.
The client sends an `Idempotency-Key` (for example a UUID per booking attempt) and simply repeats the same
request; the server returns the original `201`, `Location` and body, marked `Idempotent-Replayed: true`, and
creates nothing. The key is chosen by the client because only the client knows whether two identical requests
are one retry or two genuine bookings. It is optional so existing clients keep working, and even without it the
overlap rule stops a retry from double-booking the cabin (the retry gets `409`). A key is stored only after a
successful creation, so a failed attempt can be corrected and retried with the same key, while reusing a key
for a different booking is `409`. Concurrent retries with one key wait for the first and receive its result.

**Status codes.** `201 Created` with `Location` for a new booking, and the same `201` on a replay so a retrying
client sees exactly what the first call would have returned. `400` for a request that is wrong on its own
(missing fields, check-out not after check-in, too many guests, more than 365 nights). `404` for an unknown
booking or cabin. `409 Conflict` for a request that is valid but clashes with the current state: an overlapping
stay, a key reused with a different body, deleting a cabin that still has bookings, or shrinking a cabin below
an existing party. `409` rather than `422`, because the same request can succeed later once the state changes.

**The coming change: seasonal pricing.** A booking is priced night by night
(`BookingPriceCalculator.totalFor` asks a `NightlyRatePolicy` for each night of the stay and sums them), and the
total is stored on the booking when it is made. Today's policy is `FlatNightlyRate`. Seasonal rates are a new
policy class registered in its place, with no change to the calculator or the booking code; a stay
that crosses a season boundary is already priced correctly, existing bookings keep their agreed price, and the
availability search quotes with the same calculator, so quotes change with the seasons automatically. No
endpoint, DTO or stored data has to change. Details and alternatives are in
[docs/IMPLEMENTATION_DECISIONS.md](docs/IMPLEMENTATION_DECISIONS.md).

## Improvement beyond the brief

**Availability search: `GET /api/cabins/available?checkIn=2027-01-08&checkOut=2027-01-11&guests=2`.**

```json
[{"cabinId":1,"name":"Canopy","sleeps":2,"nights":3,"totalPrice":1950.00},
 {"cabinId":2,"name":"Riverside","sleeps":4,"nights":3,"totalPrice":2700.00},
 {"cabinId":3,"name":"Forest Family","sleeps":6,"nights":3,"totalPrice":3600.00}]
```

*Why it matters.* When a guest calls asking "do you have something for two people from the 8th to the 11th?",
the front desk could previously only find out by trying bookings one cabin at a time until one did not come back
`409`, with no price until a booking existed. Now one request answers the question, with the price to quote
on the phone, cheapest first. Fewer failed booking attempts also means fewer conflicts for everyone else.

*How it fits.* It reuses the booking rules rather than restating them: the same overlap rule, the same capacity
rule, the same date checks (and error messages) and the same price calculator, so a quote is exactly the price
the booking then gets (tested), and seasonal pricing flows into quotes for free. It is read-only and takes no
locks, so it never slows down bookings. The honest limit: it is a snapshot, so a cabin can be taken between the
search and the booking; the booking then gets the usual `409` and the client searches again.

## Limitations

Everything is held in memory and coordinated with JVM-local locks. Bookings, history and idempotency keys are
lost on restart, and none of the guarantees above hold across several application instances. History is
written under the same lock as the booking change and the change is reverted if recording fails, but this is
not a database transaction: for a moment, a reader may see a change that is then reverted. There is no
authentication, so any caller can read bookings (with guest names and phone numbers) and their history (names,
with phone numbers masked); this is a known risk to address before real use. Past check-in dates are accepted. What the
tests do not cover is listed in [docs/TESTING_GUIDE.md](docs/TESTING_GUIDE.md#8-what-the-tests-do-not-cover).

## Documentation

| Document | Contents |
| --- | --- |
| [docs/HANDOVER.md](docs/HANDOVER.md) | Architecture, packages, business rules, configuration, limitations, future work |
| [docs/TESTING_GUIDE.md](docs/TESTING_GUIDE.md) | Prerequisites, running, all test commands, example requests and responses |
| [docs/IMPLEMENTATION_DECISIONS.md](docs/IMPLEMENTATION_DECISIONS.md) | Each design decision, alternatives and trade-offs |
| [docs/API_DESIGN.md](docs/API_DESIGN.md) | Phase 1 design and approved decisions |
| [docs/EXISTING_SYSTEM_ASSESSMENT.md](docs/EXISTING_SYSTEM_ASSESSMENT.md) | Phase 0 assessment of the starter project |

## What to hand in

See the lab brief. You will talk through your work in a live review.

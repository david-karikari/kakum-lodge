# Kakum Lodge: Cabins API

Starter repository for the **Spring Web Fundamentals** applied lab. Read the lab
brief alongside this repository; it explains the business, what you must deliver,
and how your work is assessed.

## What this is

The working, layered Spring Boot API (Spring Boot 4.1, JDK 21) that Kakum Lodge's front
desk uses today to list cabins and manage bookings: controller, service and repository
layers, request and response DTOs with validation, and a global error handler. It stores
data in memory.

## Running it

Needs JDK 21 and Maven.

```bash
mvn spring-boot:run      # starts the API on http://localhost:8080
mvn test                 # runs the existing tests
```

The API description is at `http://localhost:8080/swagger-ui.html`.

## The endpoints today

| Method | Path | What it does |
| --- | --- | --- |
| GET | `/api/cabins` | List the cabins |
| GET | `/api/cabins/{id}` | Fetch one cabin |
| POST | `/api/cabins` | Add a cabin |
| PUT | `/api/cabins/{id}` | Change a cabin |
| DELETE | `/api/cabins/{id}` | Remove a cabin |
| GET | `/api/bookings` | List bookings (optional `?cabinId=`) |
| GET | `/api/bookings/{id}` | Fetch one booking |
| POST | `/api/bookings` | Make a booking |
| PUT | `/api/bookings/{id}` | Change a booking |
| DELETE | `/api/bookings/{id}` | Cancel a booking |
| GET | `/api/bookings/{id}/history` | Every change to a booking, oldest first (new) |

The front desk depends on these endpoints, and the existing tests describe how they
behave today. Both must still hold when you are done.

## Booking rules (Phase 2)

All existing paths, methods, success statuses, `Location` headers and response fields are unchanged.
Design and rationale: [docs/API_DESIGN.md](docs/API_DESIGN.md).

- **No overlapping stays.** A stay is `[checkIn, checkOut)`: the check-out day is free, so back-to-back
  stays are fine. A booking or update that shares a night with another booking of the same cabin gets
  `409 Conflict`; a rejected update leaves the booking unchanged.
- **Capacity.** More guests than the cabin `sleeps` is `400` with `fields.guests`.
- **Stay length.** A stay may be at most 365 nights; a longer one is `400` with `fields.checkOut`.
- **Retry-safe creation.** `POST /api/bookings` accepts an optional `Idempotency-Key` header (1-255 characters,
  e.g. a UUID). Repeating the request with the same key and body returns the original `201` response and
  `Location` with `Idempotent-Replayed: true`, and creates nothing. The same key with a different body is `409`.
  Failed requests do not use up the key. Keys are kept for 24 hours (`lodge.idempotency.ttl`, which must be positive or the
  application will not start).
- **Agreed price.** Responses include `nights` and `totalPrice` (each night at the cabin's rate when booked).
  Changing a cabin's rate does not change existing bookings. Updating a booking re-prices it only if its cabin
  or dates change.
- **History.** Creation, updates and cancellation are recorded with before/after values and a timestamp.
  A cancelled booking returns `404` from `GET /api/bookings/{id}` and is not listed, but its history remains.
  Seeded bookings start with an empty history.
- **Cabins.** A cabin that still has active bookings cannot be deleted (`409`).
- **Errors.** Malformed JSON and invalid path/query values return `400` in the usual `ApiError` shape
  (`timestamp, status, error, message, fields`).

### Limitations

Everything is held in memory and coordinated with JVM-local locks. Bookings, history and idempotency keys are
lost on restart, and none of the guarantees above hold across several application instances. History is
written under the same lock as the booking change and the change is reverted if recording fails, but this is
not a database transaction: for a moment, a reader may see a change that is then reverted.

## What to hand in

See the lab brief. You will talk through your work in a live review.

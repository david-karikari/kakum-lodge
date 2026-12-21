package com.kakum.lodge.api;

import com.kakum.lodge.support.ConcurrentRunner.Outcome;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import static com.kakum.lodge.support.BookingJson.booking;
import static com.kakum.lodge.support.ConcurrentRunner.runTogether;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real HTTP against the embedded server on a random port, so requests run on Tomcat's worker threads
 * end to end (JSON, controller, service, locks). Each round uses its own dates and keys, so rounds
 * do not depend on each other and the shared context needs no reset.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HttpConcurrencyRestAssuredTest {

    private static final int ROUNDS = 20;
    private static final int THREADS = 12;

    @LocalServerPort
    private int port;

    @Test
    void concurrentRetriesWithTheSameIdempotencyKeyCreateOneBooking() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String key = UUID.randomUUID().toString();
            LocalDate checkIn = LocalDate.of(2028, 1, 1).plusDays(round * 5L);
            String body = booking(3, checkIn.toString(), checkIn.plusDays(2).toString(), 2);

            List<Callable<Response>> tasks = IntStream.range(0, THREADS)
                    .mapToObj(i -> (Callable<Response>) () -> postBooking(body, key)).toList();
            List<Response> responses = valuesOf(runTogether(tasks));

            assertThat(responses).extracting(Response::statusCode).as("round %d", round).containsOnly(201);
            assertThat(responses).filteredOn(r -> r.header("Idempotent-Replayed") == null).hasSize(1);
            assertThat(responses).extracting(r -> r.header("Location")).containsOnly(responses.getFirst().header("Location"));
            long id = responses.getFirst().jsonPath().getLong("id");

            List<Long> stored = bookingIdsInCabinBetween(3, checkIn, checkIn.plusDays(2));
            assertThat(stored).as("round %d stored bookings", round).containsExactly(id);
            assertThat(given().port(port).get("/api/v1/bookings/" + id + "/history").jsonPath().getList("type"))
                    .containsExactly("CREATED");
        }
    }

    @Test
    void concurrentOverlappingRequestsBookTheCabinOnce() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            LocalDate checkIn = LocalDate.of(2029, 1, 1).plusDays(round * 10L);
            List<Callable<Response>> tasks = IntStream.range(0, THREADS)
                    .mapToObj(i -> (Callable<Response>) () -> postBooking(
                            booking(3, checkIn.plusDays(i % 3).toString(), checkIn.plusDays(4).toString(), 2), null))
                    .toList();
            List<Response> responses = valuesOf(runTogether(tasks));

            assertThat(responses).extracting(Response::statusCode).as("round %d", round).containsOnly(201, 409);
            assertThat(responses).filteredOn(r -> r.statusCode() == 201).hasSize(1);
            assertThat(bookingIdsInCabinBetween(3, checkIn, checkIn.plusDays(4))).hasSize(1);
        }
    }

    /** Fails with the thread's own exception (e.g. a connection error) rather than a confusing null later. */
    private static List<Response> valuesOf(List<Outcome<Response>> outcomes) {
        assertThat(outcomes).allSatisfy(o -> assertThat(o.error()).as("request failed with an exception").isNull());
        return outcomes.stream().map(Outcome::value).toList();
    }

    private Response postBooking(String body, String idempotencyKey) {
        var request = given().port(port).contentType(ContentType.JSON).body(body);
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return request.post("/api/v1/bookings");
    }

    /** Ids of active bookings in the cabin whose stay overlaps [from, to). */
    private List<Long> bookingIdsInCabinBetween(long cabinId, LocalDate from, LocalDate to) {
        List<java.util.Map<String, Object>> bookings = given().port(port).queryParam("cabinId", cabinId)
                .get("/api/v1/bookings").jsonPath().getList("$");
        return bookings.stream()
                .filter(b -> LocalDate.parse((String) b.get("checkIn")).isBefore(to)
                        && from.isBefore(LocalDate.parse((String) b.get("checkOut"))))
                .map(b -> ((Number) b.get("id")).longValue())
                .toList();
    }
}

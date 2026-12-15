package io.blaster.architecture.fixtures.runtime;

import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

final class ClockMatrix {
    void systemClocks(ZoneId zone) {
        System.currentTimeMillis();
        Instant.now();
        Clock.systemUTC();
        Clock.systemDefaultZone();
        Clock.system(zone);
        Clock.tickMillis(zone);
        Clock.tickSeconds(zone);
        Clock.tickMinutes(zone);
        InstantSource.system();
    }

    void calendarClocks(ZoneId zone) {
        LocalDate.now();
        LocalDate.now(zone);
        LocalDateTime.now();
        LocalDateTime.now(zone);
        LocalTime.now();
        LocalTime.now(zone);
        OffsetDateTime.now();
        OffsetDateTime.now(zone);
        OffsetTime.now();
        OffsetTime.now(zone);
        ZonedDateTime.now();
        ZonedDateTime.now(zone);
    }

    void systemReferences() {
        capture((LongSupplier) System::currentTimeMillis);
        capture((Supplier<Instant>) Instant::now);
        capture((Supplier<Clock>) Clock::systemUTC);
        capture((Supplier<Clock>) Clock::systemDefaultZone);
        capture((Function<ZoneId, Clock>) Clock::system);
        capture((Function<ZoneId, Clock>) Clock::tickMillis);
        capture((Function<ZoneId, Clock>) Clock::tickSeconds);
        capture((Function<ZoneId, Clock>) Clock::tickMinutes);
        capture((Supplier<InstantSource>) InstantSource::system);
    }

    void calendarReferences() {
        capture((Supplier<LocalDate>) LocalDate::now);
        capture((Function<ZoneId, LocalDate>) LocalDate::now);
        capture((Supplier<LocalDateTime>) LocalDateTime::now);
        capture((Function<ZoneId, LocalDateTime>) LocalDateTime::now);
        capture((Supplier<LocalTime>) LocalTime::now);
        capture((Function<ZoneId, LocalTime>) LocalTime::now);
        capture((Supplier<OffsetDateTime>) OffsetDateTime::now);
        capture((Function<ZoneId, OffsetDateTime>) OffsetDateTime::now);
        capture((Supplier<OffsetTime>) OffsetTime::now);
        capture((Function<ZoneId, OffsetTime>) OffsetTime::now);
        capture((Supplier<ZonedDateTime>) ZonedDateTime::now);
        capture((Function<ZoneId, ZonedDateTime>) ZonedDateTime::now);
    }

    void injectedClocks(Clock clock, InstantSource source) {
        System.nanoTime();
        Instant.now(clock);
        LocalDate.now(clock);
        LocalDateTime.now(clock);
        LocalTime.now(clock);
        OffsetDateTime.now(clock);
        OffsetTime.now(clock);
        ZonedDateTime.now(clock);

        capture((Supplier<Instant>) source::instant);
        capture((LongSupplier) System::nanoTime);
    }

    private static void capture(Object reference) {
    }
}

package io.blaster.architecture.fixtures.runtime;

import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

final class AsyncMatrix {
    void futureReferences(CompletableFuture<String> input) {
        capture((Function<Function<String, Integer>, Object>) input::thenApplyAsync);
        capture((Consumer<Consumer<String>>) input::thenAcceptAsync);
        capture((Consumer<Runnable>) input::thenRunAsync);
        capture((Function<Function<String, CompletionStage<String>>, Object>) input::thenComposeAsync);
        capture((Function<BiFunction<String, Throwable, String>, Object>) input::handleAsync);
        capture((Consumer<BiConsumer<String, Throwable>>) input::whenCompleteAsync);
        capture((Function<Function<Throwable, String>, Object>) input::exceptionallyAsync);
        capture((Function<Function<Throwable, CompletionStage<String>>, Object>) input::exceptionallyComposeAsync);
        capture((BiFunction<CompletionStage<String>, BiFunction<String, String, String>, Object>) input::thenCombineAsync);
        capture((BiFunction<CompletionStage<String>, BiConsumer<String, String>, Object>) input::thenAcceptBothAsync);
        capture((BiFunction<CompletionStage<String>, Runnable, Object>) input::runAfterBothAsync);
        capture((BiFunction<CompletionStage<String>, Function<String, Integer>, Object>) input::applyToEitherAsync);
        capture((BiFunction<CompletionStage<String>, Consumer<String>, Object>) input::acceptEitherAsync);
        capture((BiFunction<CompletionStage<String>, Runnable, Object>) input::runAfterEitherAsync);
    }

    void stageReferences(CompletionStage<String> input) {
        capture((Function<Function<String, Integer>, Object>) input::thenApplyAsync);
        capture((Consumer<Consumer<String>>) input::thenAcceptAsync);
        capture((Consumer<Runnable>) input::thenRunAsync);
        capture((Function<Function<String, CompletionStage<String>>, Object>) input::thenComposeAsync);
        capture((Function<BiFunction<String, Throwable, String>, Object>) input::handleAsync);
        capture((Consumer<BiConsumer<String, Throwable>>) input::whenCompleteAsync);
        capture((Function<Function<Throwable, String>, Object>) input::exceptionallyAsync);
        capture((Function<Function<Throwable, CompletionStage<String>>, Object>) input::exceptionallyComposeAsync);
        capture((BiFunction<CompletionStage<String>, BiFunction<String, String, String>, Object>) input::thenCombineAsync);
        capture((BiFunction<CompletionStage<String>, BiConsumer<String, String>, Object>) input::thenAcceptBothAsync);
        capture((BiFunction<CompletionStage<String>, Runnable, Object>) input::runAfterBothAsync);
        capture((BiFunction<CompletionStage<String>, Function<String, Integer>, Object>) input::applyToEitherAsync);
        capture((BiFunction<CompletionStage<String>, Consumer<String>, Object>) input::acceptEitherAsync);
        capture((BiFunction<CompletionStage<String>, Runnable, Object>) input::runAfterEitherAsync);
    }

    void staticReferences() {
        capture((Consumer<Runnable>) CompletableFuture::runAsync);
        capture((Function<Supplier<String>, CompletableFuture<String>>) CompletableFuture::supplyAsync);
        capture((BiFunction<CompletableFuture<String>, Supplier<String>, CompletableFuture<String>>) CompletableFuture::completeAsync);
        capture((BiFunction<Long, TimeUnit, Object>) CompletableFuture::delayedExecutor);
        capture((Supplier<ForkJoinPool>) ForkJoinPool::commonPool);
    }

    void streamReferences(Collection<String> collection, Stream<String> stream, IntStream ints,
            LongStream longs, DoubleStream doubles) {
        capture((Supplier<Stream<String>>) collection::parallelStream);
        capture((Supplier<Stream<String>>) stream::parallel);
        capture((Supplier<IntStream>) ints::parallel);
        capture((Supplier<LongStream>) longs::parallel);
        capture((Supplier<DoubleStream>) doubles::parallel);
    }

    void sequential(Collection<String> collection, Stream<String> stream, IntStream ints,
            LongStream longs, DoubleStream doubles) {
        collection.stream();
        stream.sequential();
        ints.sequential();
        longs.sequential();
        doubles.sequential();
    }

    private static void capture(Object reference) {
    }
}

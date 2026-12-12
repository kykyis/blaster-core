package io.blaster.architecture.fixtures.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

final class AsyncCalls {
    void futureContinuations(CompletableFuture<String> input, Runnable action) {
        input.thenApplyAsync(String::length);
        input.thenAcceptAsync(String::trim);
        input.thenRunAsync(action);
        input.thenComposeAsync(CompletableFuture::completedFuture);
    }

    void futureCompletion(CompletableFuture<String> input, BiConsumer<String, Throwable> observer) {
        input.handleAsync((value, failure) -> value);
        input.whenCompleteAsync(observer);
        input.exceptionallyAsync(Throwable::getMessage);
        input.exceptionallyComposeAsync(CompletableFuture::failedFuture);
    }

    void futureCombination(CompletableFuture<String> input, CompletionStage<String> other, Runnable action) {
        input.thenCombineAsync(other, String::concat);
        input.thenAcceptBothAsync(other, String::concat);
        input.runAfterBothAsync(other, action);

        input.applyToEitherAsync(other, String::length);
        input.acceptEitherAsync(other, String::trim);
        input.runAfterEitherAsync(other, action);
    }

    void stageContinuations(CompletionStage<String> input, Runnable action) {
        input.thenApplyAsync(String::length);
        input.thenAcceptAsync(String::trim);
        input.thenRunAsync(action);
        input.thenComposeAsync(CompletableFuture::completedFuture);
    }

    void stageCompletion(CompletionStage<String> input, BiConsumer<String, Throwable> observer) {
        input.handleAsync((value, failure) -> value);
        input.whenCompleteAsync(observer);
        input.exceptionallyAsync(Throwable::getMessage);
        input.exceptionallyComposeAsync(CompletableFuture::failedFuture);
    }

    void stageCombination(CompletionStage<String> input, CompletionStage<String> other, Runnable action) {
        input.thenCombineAsync(other, String::concat);
        input.thenAcceptBothAsync(other, String::concat);
        input.runAfterBothAsync(other, action);

        input.applyToEitherAsync(other, String::length);
        input.acceptEitherAsync(other, String::trim);
        input.runAfterEitherAsync(other, action);
    }

    CompletionStage<String> explicitRecovery(CompletionStage<String> input, Executor executor) {
        return input.exceptionallyComposeAsync(CompletableFuture::failedFuture, executor);
    }

    CompletableFuture<String> explicitRecovery(CompletableFuture<String> input, Executor executor) {
        return input.exceptionallyComposeAsync(CompletableFuture::failedFuture, executor);
    }

    Function<Function<String, Integer>, CompletableFuture<Integer>> methodReference(CompletableFuture<String> input) {
        return input::thenApplyAsync;
    }

    CompletableFuture<Integer> inheritedFuture(DerivedFuture input) {
        return input.thenApplyAsync(String::length);
    }

    CompletableFuture<String> implicitCompletion(CompletableFuture<String> input) {
        return input.completeAsync(() -> "done");
    }

    CompletableFuture<String> explicitCompletion(CompletableFuture<String> input, Executor executor) {
        return input.completeAsync(() -> "done", executor);
    }

    Executor implicitDelay() {
        return CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS);
    }

    Executor explicitDelay(Executor executor) {
        return CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS, executor);
    }

    CompletionStage<Integer> explicitStage(CompletionStage<String> input, Executor executor) {
        return input.thenApplyAsync(String::length, executor);
    }

    CompletableFuture<Integer> explicitFuture(CompletableFuture<String> input, Executor executor) {
        return input.thenApplyAsync(String::length, executor);
    }

    ForkJoinPool commonPool() {
        return ForkJoinPool.commonPool();
    }

    Stream<String> interfaceCollection(Collection<String> input) {
        return input.parallelStream();
    }

    Stream<String> concreteCollection(ArrayList<String> input) {
        return input.parallelStream();
    }

    Stream<String> parallel(Stream<String> input) {
        return input.parallel();
    }

    IntStream parallelInts(IntStream input) {
        return input.parallel();
    }

    LongStream parallelLongs(LongStream input) {
        return input.parallel();
    }

    DoubleStream parallelDoubles(DoubleStream input) {
        return input.parallel();
    }

    static final class DerivedFuture extends CompletableFuture<String> {
    }
}

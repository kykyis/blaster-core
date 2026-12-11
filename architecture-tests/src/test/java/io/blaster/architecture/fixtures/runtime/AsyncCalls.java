package io.blaster.architecture.fixtures.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

final class AsyncCalls {
    CompletableFuture<Integer> future(CompletableFuture<String> input) {
        return input.thenApplyAsync(String::length);
    }

    CompletionStage<Integer> stage(CompletionStage<String> input, CompletionStage<Integer> other) {
        return input.thenCombineAsync(other, (value, offset) -> value.length() + offset);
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

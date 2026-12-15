package io.blaster.architecture.fixtures.runtime;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;

final class ResourceMatrix {
    void threads(ThreadGroup group, Runnable work) {
        new Thread();
        new Thread(work);
        new Thread(group, work);
        new Thread("probe");
        new Thread(group, "probe");
        new Thread(work, "probe");
        new Thread(group, work, "probe");
        new Thread(group, work, "probe", 0);
        new Thread(group, work, "probe", 0, false);
        Thread.startVirtualThread(work);
        Thread.ofPlatform().start(work);
        Thread.ofPlatform().unstarted(work);
    }

    void threadReferences() {
        capture((Supplier<Thread>) Thread::new);
        capture((Function<Runnable, Thread>) Thread::new);
        capture((Function<Runnable, Thread>) Thread::startVirtualThread);
    }

    void factories(ThreadFactory factory) {
        Executors.newFixedThreadPool(1);
        Executors.newFixedThreadPool(1, factory);
        Executors.newSingleThreadExecutor();
        Executors.newSingleThreadExecutor(factory);
        Executors.newCachedThreadPool();
        Executors.newCachedThreadPool(factory);
        Executors.newWorkStealingPool();
        Executors.newWorkStealingPool(1);
        Executors.newThreadPerTaskExecutor(factory);
        Executors.newVirtualThreadPerTaskExecutor();
        Executors.newSingleThreadScheduledExecutor();
        Executors.newSingleThreadScheduledExecutor(factory);
        Executors.newScheduledThreadPool(1);
        Executors.newScheduledThreadPool(1, factory);
    }

    void factoryReferences() {
        capture((IntFunction<?>) Executors::newFixedThreadPool);
        capture((Supplier<?>) Executors::newSingleThreadExecutor);
        capture((Function<ThreadFactory, ?>) Executors::newThreadPerTaskExecutor);
        capture((Supplier<?>) Executors::newVirtualThreadPerTaskExecutor);
    }

    void pools(ThreadFactory factory, RejectedExecutionHandler handler) {
        new ForkJoinPool();
        new ForkJoinPool(1);
        new ForkJoinPool(1, ForkJoinPool.defaultForkJoinWorkerThreadFactory, null, false);
        new ForkJoinPool(1, ForkJoinPool.defaultForkJoinWorkerThreadFactory, null, false,
                0, 1, 1, pool -> true, 1, TimeUnit.SECONDS);

        new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory);
        new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), handler);
        new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory, handler);

        new ScheduledThreadPoolExecutor(1);
        new ScheduledThreadPoolExecutor(1, factory);
        new ScheduledThreadPoolExecutor(1, handler);
        new ScheduledThreadPoolExecutor(1, factory, handler);
    }

    void poolReferences() {
        capture((Supplier<ForkJoinPool>) ForkJoinPool::new);
        capture((IntFunction<ForkJoinPool>) ForkJoinPool::new);
        capture((IntFunction<ScheduledThreadPoolExecutor>) ScheduledThreadPoolExecutor::new);
    }

    void injectedResources(Executor executor, ThreadFactory factory, Runnable work) {
        executor.execute(work);
        factory.newThread(work);
        capture((Function<Runnable, Thread>) factory::newThread);
    }

    private static void capture(Object reference) {
    }
}

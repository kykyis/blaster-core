package io.blaster.architecture.fixtures.runtime;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class ResourceCalls {
    public Thread constructedThread(Runnable work) {
        return new Thread(work);
    }

    public void constructedAndStartedThread(Runnable work) {
        var thread = new Thread(work);
        thread.start();
    }

    public Thread virtualThread(Runnable work) {
        return Thread.startVirtualThread(work);
    }

    public Thread builderStartedThread(Runnable work) {
        return Thread.ofVirtual().start(work);
    }

    public Thread builderUnstartedThread(Runnable work) {
        return Thread.ofVirtual().unstarted(work);
    }

    public Thread.Builder.OfVirtual virtualThreadBuilder() {
        return Thread.ofVirtual();
    }

    public Consumer<Runnable> virtualThreadMethodReference() {
        return Thread::startVirtualThread;
    }

    public ExecutorService executorFactory() {
        return Executors.newFixedThreadPool(1);
    }

    public void executorFactories(ThreadFactory factory) {
        Executors.newSingleThreadExecutor();
        Executors.newCachedThreadPool();
        Executors.newWorkStealingPool();

        Executors.newThreadPerTaskExecutor(factory);
        Executors.newVirtualThreadPerTaskExecutor();

        Executors.newSingleThreadScheduledExecutor();
        Executors.newScheduledThreadPool(1);
    }

    public ForkJoinPool forkJoinPool() {
        return new ForkJoinPool();
    }

    public void scheduledPools(ThreadFactory factory, RejectedExecutionHandler handler) {
        new ScheduledThreadPoolExecutor(1);
        new ScheduledThreadPoolExecutor(1, factory);
        new ScheduledThreadPoolExecutor(1, handler);
        new ScheduledThreadPoolExecutor(1, factory, handler);
    }

    public ExecutorService executorConstructor() {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>());
    }

    public ThreadFactory virtualThreadFactory() {
        return Thread.ofVirtual().name("probe-", 0).factory();
    }

    public Thread injectedThreadFactory(ThreadFactory factory, Runnable work) {
        return factory.newThread(work);
    }

    public void injectedExecutor(Executor executor, Runnable work) {
        executor.execute(work);
    }
}

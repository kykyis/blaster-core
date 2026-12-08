package io.blaster.api.data;

/** Scenario access to a pool owned by the current run. */
public interface DataPool {
    DataSchema schema();

    PoolResult next() throws InterruptedException;
}

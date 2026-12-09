package io.blaster.api.data;

/** An exclusive delivery owned by one virtual user. Closing it returns the row once. */
public interface DataLease extends AutoCloseable {
    DataRow row();

    int position();

    long generation();

    /** Whether this generation is still the position's current delivery. */
    boolean active();

    @Override
    void close();
}

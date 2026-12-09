package io.blaster.api.data;

/** An exclusive delivery owned by one virtual user. Closing it returns the row once. */
public interface DataLease extends AutoCloseable {
    DataRow row();

    int position();

    long generation();

    @Override
    void close();
}

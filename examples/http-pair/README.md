# Two named HTTP clients

This profile runs the order scenario against two independently configured HTTP
clients. Set `PRIMARY_URL` and `SECONDARY_URL` to services implementing the
order endpoints described in the HTTP example.

```sh
./gradlew :blaster-cli:installDist
./blaster-cli/build/install/blaster/bin/blaster validate examples/http-pair/run.yaml
./blaster-cli/build/install/blaster/bin/blaster run examples/http-pair/run.yaml
```

Java callers can supply two `ClientSpec` values to `Bootstrap.start` with
the same names, HTTP client types and `HttpClientSettings`. The profile shows
both the legacy `baseUrl` form and the `settings` mapping.

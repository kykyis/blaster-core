# Blaster starter

The application registers the Java scenario in `src/StarterScenario.java`. Its sample
profile in `run.yaml` uses one local virtual user for 250 milliseconds.

With JDK 25, run these commands from the project directory.

```sh
sh build.sh validate run.yaml
sh build.sh run run.yaml
```

On Windows use `build.bat validate run.yaml` and `build.bat run run.yaml`.
Calling the build script without arguments compiles the Java sources.
The libraries in `lib` come from the Blaster installation that generated this project.

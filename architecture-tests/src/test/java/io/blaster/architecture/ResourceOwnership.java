package io.blaster.architecture;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.lang.constant.DirectMethodHandleDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Joins scanner locations to the actual instructions, including method references. */
public final class ResourceOwnership {
    private static final String START = "java.lang.Thread#startVirtualThread(java.lang.Runnable)";
    private static final String BUILDER_START = "java.lang.Thread$Builder#start(java.lang.Runnable)";
    private static final String UNSTARTED = "java.lang.Thread$Builder#unstarted(java.lang.Runnable)";
    private static final String TIMER = "java.util.concurrent.ScheduledThreadPoolExecutor#<init>(int)";
    private static final String THREAD_TYPE = "(Ljava/lang/Runnable;)Ljava/lang/Thread;";

    private static final List<Site> DOCUMENTED = List.of(
            new Site("io.blaster.core.internal.data.PoolCancellation$Cursor", "requestCancel()V", START, true),
            new Site("io.blaster.core.internal.data.PrefetchPool",
                    "<init>(Lio/blaster/core/run/plan/TestPool;Lio/blaster/spi/data/DataCursor;)V", UNSTARTED, false),
            new Site("io.blaster.core.internal.data.PrefetchPool", "stopDelivery()V", START, false),
            new Site("io.blaster.core.internal.lifecycle.RejectedSubmission",
                    "start(Ljava/lang/Runnable;Ljava/util/concurrent/RejectedExecutionException;)V", BUILDER_START,
                    false),
            new Site("io.blaster.core.internal.runtime.RunControl",
                    "publish(Lio/blaster/core/run/result/RunOutcome;)V", START, false),
            new Site("io.blaster.core.internal.runtime.RunControl",
                    "deliver(Ljava/util/List;)V", START, true),
            new Site("io.blaster.core.internal.runtime.VuControl", "cancelAndSignal(Ljava/lang/String;)V", START,
                    true),
            new Site("io.blaster.core.internal.time.ScheduledDeadlineTimer",
                    "<init>(Lio/blaster/core/internal/time/NanoClock;)V", TIMER, false),
            new Site("io.blaster.core.run.RunHandle",
                    "reservePublisher(Ljava/util/concurrent/CompletableFuture;)Ljava/util/concurrent/CompletableFuture;",
                    BUILDER_START, false),
            new Site("io.blaster.core.run.RunHandle", "failFinalization(Ljava/lang/Throwable;)V", START, true),
            new Site("io.blaster.core.run.Runner",
                    "lambda$coordinate$0(Ljava/util/LinkedHashMap;Lio/blaster/core/internal/runtime/RunControl;"
                            + "Ljava/util/LinkedHashMap;Ljava/lang/String;)V",
                    START, true));

    private ResourceOwnership() {
    }

    public static void main(String[] args) throws IOException {
        var root = Path.of(args[0]);
        var findings = Files.readAllLines(Path.of(args[1]));
        var sites = new ArrayList<Site>();
        for (var finding : findings) {
            var fields = finding.split("\t");
            sites.add(resolve(root, fields[0], fields[1], fields[2]));
        }

        var lines = new ArrayList<String>();
        for (int index = 0; index < findings.size(); index++) {
            var site = sites.get(index);
            var documented = DOCUMENTED.contains(site) && Collections.frequency(sites, site) == 1;
            var category = documented ? "Documented owner" : "Ownership review";
            var location = findings.get(index).split("\t")[2];
            lines.add(category + ": " + site + " (" + location + ")");
        }

        for (var expected : DOCUMENTED) {
            if (!sites.contains(expected)) {
                lines.add("Missing ownership site: " + expected);
            }
        }
        Files.write(Path.of(args[2]), lines.stream().sorted().toList());
    }

    private static Site resolve(Path root, String signature, String owner, String location) throws IOException {
        var model = ClassFile.of().parse(root.resolve(owner.replace('.', '/') + ".class"));
        var matches = new ArrayList<Site>();
        for (var method : model.methods()) {
            collect(method, owner, signature, location, matches);
        }

        if (matches.size() == 1) {
            return matches.getFirst();
        }
        return new Site(owner, "unresolved(" + matches.size() + " candidates)", signature, false);
    }

    private static void collect(MethodModel method, String owner, String signature, String location,
            List<Site> matches) {
        if (method.code().isEmpty()) {
            return;
        }

        var caller = method.methodName().stringValue() + method.methodType().stringValue();
        int line = -1;
        for (var element : method.code().orElseThrow()) {
            if (element instanceof LineNumber number) {
                line = number.line();
                continue;
            }
            if (line < 0 || !location.endsWith(":" + line)) {
                continue;
            }

            if (element instanceof InvokeInstruction call) {
                var target = call.owner().asInternalName() + "." + call.name().stringValue()
                        + call.type().stringValue();
                if (matchesTarget(owner, signature, target)) {
                    matches.add(new Site(owner, caller, signature, false));
                }
            } else if (element instanceof InvokeDynamicInstruction dynamic) {
                collectReferences(dynamic, new Site(owner, caller, signature, true), matches);
            }
        }
    }

    private static void collectReferences(InvokeDynamicInstruction dynamic, Site site, List<Site> matches) {
        for (var argument : dynamic.bootstrapArgs()) {
            if (!(argument instanceof DirectMethodHandleDesc handle)) {
                continue;
            }

            var descriptor = handle.owner().descriptorString();
            var target = descriptor.substring(1, descriptor.length() - 1) + "." + handle.methodName()
                    + handle.lookupDescriptor();
            if (matchesTarget(site.owner(), site.signature(), target)) {
                matches.add(site);
            }
        }
    }

    private static boolean matchesTarget(String owner, String signature, String target) {
        return switch (signature) {
            case START -> target.equals("java/lang/Thread.startVirtualThread" + THREAD_TYPE);
            case BUILDER_START -> owner.equals("io.blaster.core.run.RunHandle")
                    ? target.equals("java/lang/Thread$Builder$OfVirtual.start" + THREAD_TYPE)
                    : target.equals("java/lang/Thread$Builder$OfPlatform.start" + THREAD_TYPE);
            case UNSTARTED -> target.equals("java/lang/Thread$Builder$OfVirtual.unstarted" + THREAD_TYPE);
            case TIMER -> target.equals("java/util/concurrent/ScheduledThreadPoolExecutor.<init>(I)V");
            default -> false;
        };
    }

    private record Site(String owner, String caller, String signature, boolean reference) {
        @Override
        public String toString() {
            return owner + "#" + caller + (reference ? " references " : " calls ") + signature;
        }
    }
}

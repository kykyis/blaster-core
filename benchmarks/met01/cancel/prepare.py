"""Prepare instrumented copies of the baseline runtime sources."""
from pathlib import Path
import sys

source = Path(sys.argv[1]) / "blaster-core/src/main/java/io/blaster/core/internal/runtime"
destination = Path(sys.argv[2]) / "io/blaster/core/internal/runtime"
destination.mkdir(parents=True, exist_ok=True)


def replace_once(text, before, after):
    if text.count(before) != 1:
        raise ValueError(f"Expected exactly one occurrence of {before!r}")
    return text.replace(before, after, 1)


control = (source / "RunControl.java").read_text()
control = replace_once(
    control,
    "private List<InterruptDelivery> reserveSignals(VuControl caller) {",
    "private List<InterruptDelivery> reserveSignals(VuControl caller) {\n"
    '        CancellationEvents.mark("reserveBegin");',
)
control = replace_once(
    control,
    "        return signals;\n    }\n\n    private static void deliver",
    '        CancellationEvents.mark("reserveEnd");\n'
    "        return signals;\n    }\n\n    private static void deliver",
)
control = replace_once(
    control,
    "private static void deliver(List<InterruptDelivery> signals) {",
    "private static void deliver(List<InterruptDelivery> signals) {\n"
    '        CancellationEvents.mark("submitBegin");',
)
control = replace_once(
    control,
    "            signal.submit(Thread::startVirtualThread);\n        }",
    "            signal.submit(Thread::startVirtualThread);\n        }\n"
    '        CancellationEvents.mark("submitEnd");',
)
(destination / "RunControl.java").write_text(control)

delivery = (source / "InterruptDelivery.java").read_text()
delivery = replace_once(
    delivery,
    "        try {\n            target.interrupt();",
    '        CancellationEvents.mark("signalBegin");\n'
    "        try {\n            target.interrupt();",
)
delivery = replace_once(
    delivery,
    "        }\n\n        if (wakeup != null) {\n            wakeup.run();\n        }",
    "        } finally {\n"
    '            CancellationEvents.mark("signalEnd");\n'
    "        }\n\n        if (wakeup != null) {\n            wakeup.run();\n        }",
)
(destination / "InterruptDelivery.java").write_text(delivery)

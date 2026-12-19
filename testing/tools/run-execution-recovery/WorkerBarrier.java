import com.sun.jdi.ObjectReference;
import com.sun.jdi.StringReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.Bootstrap;
import com.sun.jdi.LongValue;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.MethodEntryEvent;
import com.sun.jdi.event.MethodExitEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.EventRequest;

import java.util.List;
import java.util.UUID;

/** Test-only JDWP barrier for a disposable Worker. Never resumes a hit before the harness releases it. */
public class WorkerBarrier {
    public static void main(String[] args) throws Exception {
        if (args.length < 6 || args.length > 9) {
            throw new IllegalArgumentException("host port class method entry|exit run-id [reason|-] [hit-number] [run-arg-index]");
        }
        boolean entry = switch (args[4]) {
            case "entry" -> true;
            case "exit" -> false;
            default -> throw new IllegalArgumentException("Expected entry or exit");
        };
        UUID runId = UUID.fromString(args[5]);
        String reason = args.length >= 7 && !args[6].equals("-") ? args[6] : null;
        int hitNumber = args.length >= 8 ? Integer.parseInt(args[7]) : 1;
        int runArgIndex = args.length == 9 ? Integer.parseInt(args[8]) : 0;
        if (hitNumber < 1 || runArgIndex < 0) {
            throw new IllegalArgumentException("Hit number must be positive and Run argument index non-negative");
        }

        AttachingConnector connector = Bootstrap.virtualMachineManager().attachingConnectors().stream()
                .filter(candidate -> candidate.name().equals("com.sun.jdi.SocketAttach"))
                .findFirst().orElseThrow();
        var arguments = connector.defaultArguments();
        arguments.get("hostname").setValue(args[0]);
        arguments.get("port").setValue(args[1]);
        var vm = connector.attach(arguments);
        try {
            awaitBarrier(vm, args[2], args[3], entry, runId, reason, hitNumber, runArgIndex);
        } finally {
            try {
                vm.dispose();
            } catch (com.sun.jdi.VMDisconnectedException disconnected) {
                // Expected when the harness has killed the Worker at the barrier.
            }
        }
    }

    private static void awaitBarrier(VirtualMachine vm, String className, String methodName, boolean entry,
            UUID runId, String reason, int hitNumber, int runArgIndex) throws Exception {
        var requests = vm.eventRequestManager();
        EventRequest request;
        if (entry) {
            var methodEntry = requests.createMethodEntryRequest();
            methodEntry.addClassFilter(className);
            request = methodEntry;
        } else {
            var methodExit = requests.createMethodExitRequest();
            methodExit.addClassFilter(className);
            request = methodExit;
        }
        request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        request.enable();
        System.out.println("ARMED");
        System.out.flush();

        int hits = 0;
        while (true) {
            EventSet events = vm.eventQueue().remove();
            for (var event : events) {
                if (event instanceof VMDeathEvent || event instanceof VMDisconnectEvent) {
                    throw new IllegalStateException("Worker terminated before reaching the barrier");
                }
                List<Value> arguments = null;
                if (event instanceof MethodEntryEvent entered && entered.method().name().equals(methodName)) {
                    arguments = entered.thread().frame(0).getArgumentValues();
                } else if (event instanceof MethodExitEvent exited && exited.method().name().equals(methodName)) {
                    arguments = exited.thread().frame(0).getArgumentValues();
                }
                if (arguments != null && matches(arguments, runId, reason, runArgIndex) && ++hits == hitNumber) {
                    System.out.printf("HIT %s.%s %s run=%s%s%n", className, methodName, entry ? "entry" : "exit",
                            runId, describeFence(arguments.get(runArgIndex)));
                    System.out.flush();
                    // The harness checks durable state from outside the JVM then kills the Worker.
                    // A release command also permits using the barrier for non-crash characterization.
                    if (System.in.read() == 'r') {
                        requests.deleteEventRequest(request);
                        events.resume();
                        return;
                    }
                    throw new IllegalStateException("Barrier control closed without explicit release");
                }
            }
            events.resume();
        }
    }

    private static boolean matches(List<Value> arguments, UUID runId, String reason, int runArgIndex) {
        if (arguments.size() <= runArgIndex || !(arguments.get(runArgIndex) instanceof ObjectReference argument)) {
            return false;
        }
        Value id = isRunWork(argument) ? field(argument, "runId") : argument;
        if (!runId.equals(asUuid(id))) {
            return false;
        }
        int reasonIndex = runArgIndex + 1;
        return reason == null || (arguments.size() > reasonIndex && arguments.get(reasonIndex) instanceof StringReference text
                && reason.equals(text.value()));
    }

    private static String describeFence(Value argument) {
        if (!(argument instanceof ObjectReference work) || !isRunWork(work)) {
            return "";
        }
        return " worker=" + asString(field(work, "workerId"))
                + " incarnation=" + asUuid(field(work, "incarnationId"))
                + " resourceVersion=" + ((LongValue) field(work, "resourceVersion")).value()
                + " node=" + asString(field(work, "nodeId"))
                + " attempt=" + asUuid(field(work, "attemptId"));
    }

    private static boolean isRunWork(ObjectReference value) {
        return value.referenceType().name().equals("ru.hgd.sdlc.application.execution.RunWork");
    }

    private static Value field(ObjectReference value, String name) {
        return value.getValue(value.referenceType().fieldByName(name));
    }

    private static String asString(Value value) {
        return value instanceof StringReference text ? text.value() : null;
    }

    private static UUID asUuid(Value value) {
        if (!(value instanceof ObjectReference id) || !id.referenceType().name().equals("java.util.UUID")) {
            return null;
        }
        var most = (LongValue) field(id, "mostSigBits");
        var least = (LongValue) field(id, "leastSigBits");
        return new UUID(most.value(), least.value());
    }
}

package ru.hgd.sdlc.adapters.internal.scheduler;

import ru.hgd.sdlc.application.scheduling.SchedulerTarget;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.UUID;

/** A domain-separated authenticated binding of the exact operation, invocation and Worker generation. */
public final class SchedulerHttpProtocol {
    public static final String VERSION = "1";
    public static final String VERSION_HEADER = "X-HGSDLC-Scheduler-Protocol-Version";
    public static final String INVOCATION_HEADER = "X-HGSDLC-Scheduler-Invocation";
    public static final String WORKER_HEADER = "X-HGSDLC-Scheduler-Worker";
    public static final String INCARNATION_HEADER = "X-HGSDLC-Scheduler-Incarnation";
    public static final String PROOF_HEADER = "X-HGSDLC-Scheduler-Proof";
    public static final String BASE_PATH = "/internal/scheduler";
    public static final String EXECUTE_PATH = BASE_PATH + "/executions/{invocationId}/execute";
    public static final String STATUS_PATH = BASE_PATH + "/executions/{invocationId}";
    public static final String WAKE_PATH = BASE_PATH + "/runs/{runId}/wake";
    private static final String LABEL = "HGSDLC scheduler internal transport key v1";

    private final byte[] key;

    public SchedulerHttpProtocol(String base64Key) {
        byte[] source = Base64.getDecoder().decode(base64Key);
        if (source.length != 32) throw new IllegalArgumentException("Scheduler transport key must be 32 bytes");
        key = mac(source, LABEL.getBytes(StandardCharsets.UTF_8));
    }

    public HttpRequest.Builder request(URI uri, String method, UUID invocationId, SchedulerTarget target) {
        return HttpRequest.newBuilder(uri)
                .header(VERSION_HEADER, VERSION)
                .header(INVOCATION_HEADER, invocationId.toString())
                .header(WORKER_HEADER, encodeWorker(target.workerId()))
                .header(INCARNATION_HEADER, target.incarnationId().toString())
                .header(PROOF_HEADER, proof(method, uri.getRawPath(), invocationId, target));
    }

    public SchedulerTarget verify(String method, String path, String version, UUID invocationId,
            String workerHeader, String incarnation, String presentedProof) {
        if (!VERSION.equals(version) || invocationId == null || workerHeader == null || incarnation == null
                || presentedProof == null) throw new IllegalArgumentException("Invalid scheduler protocol");
        String workerId = new String(Base64.getUrlDecoder().decode(workerHeader), StandardCharsets.UTF_8);
        var target = SchedulerTarget.worker(workerId, UUID.fromString(incarnation));
        if (!MessageDigest.isEqual(proof(method, path, invocationId, target).getBytes(StandardCharsets.US_ASCII),
                presentedProof.getBytes(StandardCharsets.US_ASCII))) {
            throw new IllegalArgumentException("Invalid scheduler proof");
        }
        return target;
    }

    private String proof(String method, String path, UUID invocationId, SchedulerTarget target) {
        String data = VERSION + "\n" + method + "\n" + path + "\n" + invocationId + "\n"
                + encodeWorker(target.workerId()) + "\n" + target.incarnationId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac(key, data.getBytes(StandardCharsets.UTF_8)));
    }

    private static String encodeWorker(String workerId) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(workerId.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] mac(byte[] key, byte[] input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(input);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Scheduler transport authentication is unavailable", unavailable);
        }
    }
}

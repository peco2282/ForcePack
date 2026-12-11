package com.convallyria.forcepack.velocity.fallback;

import com.convallyria.forcepack.api.utils.HashingUtil;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the mirror check against a local HTTP server, through the same download code as verify-resource-packs.
 */
class MirrorVerifierTest {

    private static final byte[] PACK = "real resource pack".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OTHER = "some other file".getBytes(StandardCharsets.UTF_8);

    private HttpServer server;
    private String base;
    private String hash;

    @BeforeEach
    void start() throws Exception {
        hash = HashingUtil.toHexString(MessageDigest.getInstance("SHA-1").digest(PACK));
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/good/", exchange -> {
            final byte[] body = exchange.getRequestURI().getPath().equalsIgnoreCase("/good/" + hash + ".zip") ? PACK : OTHER;
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/wrong/", exchange -> {
            exchange.sendResponseHeaders(200, OTHER.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(OTHER);
            }
        });
        server.createContext("/forbidden/", exchange -> {
            exchange.sendResponseHeaders(403, -1);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void correctMirrorPasses() {
        final List<MirrorVerifier.Result> results = MirrorVerifier.verify(
                List.of(new MirrorVerifier.Target(hash, List.of(base + "/good/{hash}.zip"))), MirrorVerifier.http());
        assertEquals(1, results.size());
        assertTrue(results.get(0).ok(), results.get(0).toString());
        assertEquals(base + "/good/" + hash + ".zip", results.get(0).url());
    }

    @Test
    void uppercaseHashInConfigStillPasses() {
        final List<MirrorVerifier.Result> results = MirrorVerifier.verify(
                List.of(new MirrorVerifier.Target(hash.toUpperCase(), List.of(base + "/good/{hash_lower}.zip"))), MirrorVerifier.http());
        assertTrue(results.get(0).ok(), results.get(0).toString());
    }

    @Test
    void wrongFileIsReportedAsMismatch() {
        final MirrorVerifier.Result result = MirrorVerifier.verify(
                List.of(new MirrorVerifier.Target(hash, List.of(base + "/wrong/{hash}.zip"))), MirrorVerifier.http()).get(0);
        assertFalse(result.ok());
        assertTrue(result.reason().startsWith("hash mismatch"), result.reason());
    }

    @Test
    void missingFileIsReportedAsMismatch() {
        // The mirror answers, but with a different file than the one named after the hash (forgot to upload the new pack)
        final MirrorVerifier.Result result = MirrorVerifier.verify(
                List.of(new MirrorVerifier.Target("0000000000000000000000000000000000000000", List.of(base + "/good/{hash}.zip"))), MirrorVerifier.http()).get(0);
        assertFalse(result.ok());
    }

    @Test
    void forbiddenMirrorIsReportedWithError() {
        final MirrorVerifier.Result result = MirrorVerifier.verify(
                List.of(new MirrorVerifier.Target(hash, List.of(base + "/forbidden/{hash}.zip"))), MirrorVerifier.http()).get(0);
        assertFalse(result.ok());
        assertNotNull(result.error());
        assertTrue(result.reason().contains("403"), result.reason());
    }

    @Test
    void everyMirrorIsCheckedOnceInOrder() {
        final List<String> fetched = new ArrayList<>();
        final List<MirrorVerifier.Result> results = MirrorVerifier.verify(List.of(
                new MirrorVerifier.Target(hash, List.of("https://a/{hash}.zip", "https://b/{hash}.zip")),
                new MirrorVerifier.Target(hash, List.of("https://a/{hash}.zip")),
                new MirrorVerifier.Target("", List.of("https://a/{hash}.zip"))
        ), url -> {
            fetched.add(url);
            return hash;
        });
        assertEquals(List.of("https://a/" + hash + ".zip", "https://b/" + hash + ".zip"), fetched);
        assertEquals(2, results.size());
        assertTrue(results.stream().allMatch(MirrorVerifier.Result::ok));
    }

    @Test
    void fetchErrorDoesNotStopTheOtherChecks() {
        final List<MirrorVerifier.Result> results = MirrorVerifier.verify(List.of(
                new MirrorVerifier.Target(hash, List.of("https://down/{hash}.zip", base + "/good/{hash}.zip"))
        ), url -> {
            if (url.startsWith("https://down/")) throw new java.io.IOException("connection refused");
            return MirrorVerifier.http().fetch(url);
        });
        assertEquals(2, results.size());
        assertFalse(results.get(0).ok());
        assertTrue(results.get(1).ok());
    }
}

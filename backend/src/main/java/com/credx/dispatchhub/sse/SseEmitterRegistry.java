package com.credx.dispatchhub.sse;

import com.credx.dispatchhub.config.SseProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Fan-out registry of open SSE connections, grouped by topic.
 *
 * <p>Topics are {@code trip:{id}} for a single trip's detail view and
 * {@link #POOL_TOPIC} for the driver-facing open-request pool.
 *
 * <p>In-process only: with more than one backend replica a client connected to
 * instance A would not see events published on instance B. Making this
 * multi-instance means a shared broker (Redis pub/sub, etc.); noted rather than
 * built, since the compose stack runs a single backend.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SseEmitterRegistry {

    public static final String POOL_TOPIC = "pool:requested";

    private final SseProperties properties;

    // CopyOnWriteArrayList: iteration during publish must not fail when another
    // thread disconnects mid-broadcast.
    private final Map<String, CopyOnWriteArrayList<SseEmitter>> topics = new ConcurrentHashMap<>();

    public static String tripTopic(Long tripId) {
        return "trip:" + tripId;
    }

    public SseEmitter subscribe(String topic) {
        SseEmitter emitter = new SseEmitter(properties.getTimeoutMs());

        topics.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>()).add(emitter);

        // All three callbacks matter: completion is the clean close, timeout is
        // the bounded-lifetime close, and error covers a client that vanished.
        // Missing any one leaks an emitter into the map permanently.
        emitter.onCompletion(() -> remove(topic, emitter));
        emitter.onTimeout(() -> {
            emitter.complete();
            remove(topic, emitter);
        });
        emitter.onError(e -> remove(topic, emitter));

        return emitter;
    }

    /**
     * Broadcasts an event to every subscriber of a topic.
     *
     * <p>Failures are per-emitter: one dead client must not abort delivery to
     * the rest, which is why the send is wrapped individually rather than the
     * whole loop.
     */
    public void publish(String topic, String eventName, Object payload) {
        List<SseEmitter> emitters = topics.get(topic);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name(eventName)
                        .data(payload, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                // Client went away mid-write, or the emitter is already closed.
                log.debug("Dropping dead SSE emitter on topic {}: {}", topic, e.getMessage());
                remove(topic, emitter);
                emitter.completeWithError(e);
            }
        }
    }

    /**
     * Periodic comment frame. EventSource ignores comments, so this is invisible
     * to the client but keeps proxies from closing an idle connection and
     * surfaces clients that have already disappeared.
     */
    @Scheduled(fixedDelayString = "${dispatchhub.sse.heartbeat-ms:20000}")
    public void heartbeat() {
        topics.forEach((topic, emitters) -> {
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (IOException | IllegalStateException e) {
                    remove(topic, emitter);
                    emitter.completeWithError(e);
                }
            }
        });
    }

    /** Test/diagnostic helper: how many live connections a topic has. */
    public int subscriberCount(String topic) {
        List<SseEmitter> emitters = topics.get(topic);
        return emitters == null ? 0 : emitters.size();
    }

    private void remove(String topic, SseEmitter emitter) {
        List<SseEmitter> emitters = topics.get(topic);
        if (emitters == null) {
            return;
        }
        emitters.remove(emitter);
        // Prune the key too, or a long-running server accumulates one empty
        // list per trip id ever streamed. The two-arg remove is conditional, so
        // it cannot drop a list another thread just subscribed to.
        if (emitters.isEmpty()) {
            topics.remove(topic, emitters);
        }
    }
}

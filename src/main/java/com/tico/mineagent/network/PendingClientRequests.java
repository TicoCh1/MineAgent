package com.tico.mineagent.network;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/** Replies belong to the requesting player, including acknowledgements and failures. */
public final class PendingClientRequests<T> {
    private final AtomicInteger nextId = new AtomicInteger();
    private final ConcurrentHashMap<Integer, Request<T>> requests = new ConcurrentHashMap<>();

    public Request<T> register(UUID owner, long timeoutSeconds, Predicate<T> validator) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Request<T> request;
        do {
            int id = nextId.updateAndGet(value -> value == Integer.MAX_VALUE ? 1 : value + 1);
            request = new Request<>(id, owner, future, validator);
        } while (requests.putIfAbsent(request.id(), request) != null);
        Request<T> registered = request;
        future.orTimeout(timeoutSeconds, TimeUnit.SECONDS).whenComplete((value, failure) -> requests.remove(registered.id(), registered));
        return request;
    }

    public boolean owns(int id, UUID owner) {
        Request<T> request = requests.get(id);
        return request != null && request.owner().equals(owner) && !request.future().isDone();
    }

    public boolean complete(int id, UUID owner, T result) {
        Request<T> request = requests.get(id);
        if (request == null || !request.owner().equals(owner)) return false;
        if (!request.validator().test(result)) {
            request.future().completeExceptionally(new IllegalArgumentException("Client result does not match the requested capture."));
            return false;
        }
        return request.future().complete(result);
    }

    public void fail(int id, UUID owner, Throwable failure) {
        Request<T> request = requests.get(id);
        if (request != null && request.owner().equals(owner)) request.future().completeExceptionally(failure);
    }

    public void cancel(UUID owner) {
        requests.values().stream().filter(request -> request.owner().equals(owner)).forEach(request -> request.future().cancel(false));
    }

    public void clear() {
        requests.values().forEach(request -> request.future().cancel(false));
        requests.clear();
    }

    public record Request<T>(int id, UUID owner, CompletableFuture<T> future, Predicate<T> validator) {}
}

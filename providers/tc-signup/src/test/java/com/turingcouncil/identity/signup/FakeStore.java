package com.turingcouncil.identity.signup;

import java.util.HashMap;
import java.util.Map;

import org.keycloak.models.SingleUseObjectProvider;

/**
 * In-memory SingleUseObjectProvider whose TTLs follow a hand-moved clock (seconds). Matches what
 * the guard relies on in Keycloak's Infinispan store: put overwrites value and lifespan,
 * putIfAbsent is atomic and stores an empty map, get returns null once the lifespan is over, and
 * the lifespan must be positive. Not modelled: cluster replication and transactions.
 */
class FakeStore implements SingleUseObjectProvider {

    long now = 1_000_000;
    private final Map<String, Map<String, String>> values = new HashMap<>();
    private final Map<String, Long> expires = new HashMap<>();

    private boolean live(String key) {
        Long exp = expires.get(key);
        if (exp != null && now >= exp) {
            values.remove(key);
            expires.remove(key);
        }
        return values.containsKey(key);
    }

    @Override
    public void put(String key, long lifespanSeconds, Map<String, String> notes) {
        if (lifespanSeconds <= 0) throw new IllegalArgumentException("lifespan must be positive");
        values.put(key, new HashMap<>(notes));
        expires.put(key, now + lifespanSeconds);
    }

    @Override
    public Map<String, String> get(String key) {
        return live(key) ? Map.copyOf(values.get(key)) : null;
    }

    @Override
    public Map<String, String> remove(String key) {
        Map<String, String> v = get(key);
        values.remove(key);
        expires.remove(key);
        return v;
    }

    @Override
    public boolean replace(String key, Map<String, String> notes) {
        if (!live(key)) return false;
        values.put(key, new HashMap<>(notes));
        return true;
    }

    @Override
    public boolean putIfAbsent(String key, long lifespanSeconds) {
        if (live(key)) return false;
        put(key, lifespanSeconds, Map.of());
        return true;
    }

    @Override
    public boolean contains(String key) {
        return live(key);
    }

    @Override
    public void close() {
    }
}

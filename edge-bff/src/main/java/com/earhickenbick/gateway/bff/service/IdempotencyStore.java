package com.earhickenbick.gateway.bff.service;

import com.earhickenbick.gateway.bff.api.dto.ReservationReceiptDto;
import com.earhickenbick.gateway.bff.config.GatewayProperties;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

@Component
public class IdempotencyStore {

    public record ExecutionResult(ReservationReceiptDto receipt, boolean replayed) {}

    private record StoredRecord(String requestHash, ReservationReceiptDto receipt, Instant expiresAt) {}

    private static final class KeyLock {
        int waiters;
    }

    private final Map<String, StoredRecord> records = new LinkedHashMap<>(64, 0.75f, true);
    private final Map<String, KeyLock> keyLocks = new HashMap<>();
    private final Clock clock;
    private final long ttlSeconds;
    private final int maxEntries;

    public IdempotencyStore(GatewayProperties props, Clock clock) {
        this.clock = clock;
        this.ttlSeconds = props.idempotency().ttlSeconds();
        this.maxEntries = Math.max(1, props.idempotency().maxEntries());
    }

    public String validateKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key header is required");
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() > 128) {
            throw new IllegalArgumentException("Idempotency-Key must be <= 128 characters");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                throw new IllegalArgumentException("Idempotency-Key contains invalid characters");
            }
        }
        return trimmed;
    }

    public String hashRequest(String sku, int quantity) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String canonical = sku + ":" + quantity;
            return HexFormat.of().formatHex(md.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    public ExecutionResult execute(String key, String requestHash, Supplier<ReservationReceiptDto> action) {
        KeyLock lock = acquireLock(key);
        try {
            synchronized (lock) {
                StoredRecord existing = findValid(key);
                if (existing != null) {
                    if (!existing.requestHash().equals(requestHash)) {
                        throw new IdempotencyConflictException(
                                "Idempotency-Key was already used with a different request payload");
                    }
                    return new ExecutionResult(existing.receipt(), true);
                }
                ReservationReceiptDto created = action.get();
                save(key, requestHash, created);
                return new ExecutionResult(created, false);
            }
        } finally {
            releaseLock(key, lock);
        }
    }

    public void clear() {
        synchronized (this) {
            records.clear();
        }
        synchronized (keyLocks) {
            keyLocks.clear();
        }
    }

    private KeyLock acquireLock(String key) {
        synchronized (keyLocks) {
            KeyLock lock = keyLocks.computeIfAbsent(key, k -> new KeyLock());
            lock.waiters++;
            return lock;
        }
    }

    private void releaseLock(String key, KeyLock lock) {
        synchronized (keyLocks) {
            lock.waiters--;
            if (lock.waiters <= 0) {
                keyLocks.remove(key, lock);
            }
        }
    }

    private synchronized StoredRecord findValid(String key) {
        StoredRecord record = records.get(key);
        if (record == null) {
            return null;
        }
        if (clock.instant().isAfter(record.expiresAt())) {
            records.remove(key);
            return null;
        }
        return record;
    }

    private synchronized void save(String key, String requestHash, ReservationReceiptDto receipt) {
        Instant now = clock.instant();
        records.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt()));
        records.put(key, new StoredRecord(requestHash, receipt, now.plusSeconds(ttlSeconds)));
        while (records.size() > maxEntries) {
            Iterator<String> it = records.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }
}

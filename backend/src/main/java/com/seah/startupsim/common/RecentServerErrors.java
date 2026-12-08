package com.seah.startupsim.common;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import org.springframework.stereotype.Component;

/** 인스턴스마다 최근 서버 오류만 보관한다. DB에는 기록하지 않는다. */
@Component
public class RecentServerErrors {
    private static final int CAPACITY = 200; // 임의 지정
    private final ArrayDeque<Entry> entries = new ArrayDeque<>(CAPACITY);

    public synchronized void add(Entry entry) {
        if (entries.size() == CAPACITY) entries.removeLast();
        entries.addFirst(entry);
    }

    public synchronized List<Entry> snapshot() {
        return List.copyOf(entries);
    }

    public record Entry(Instant time, int status, String path, String requestId, String type, String message) {}
}

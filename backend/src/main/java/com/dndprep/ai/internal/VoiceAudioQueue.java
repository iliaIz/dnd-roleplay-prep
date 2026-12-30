package com.dndprep.ai.internal;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Mixed audio/control queue for one direction of a voice session.
 *
 * <p>Audio frames are capped at {@value #MAX_AUDIO_FRAMES}; when full, the oldest audio frame is
 * dropped. Control events are never dropped and keep insertion order relative to queued audio.
 */
final class VoiceAudioQueue {

    static final int MAX_AUDIO_FRAMES = 50;

    static final class Entry {

        private final byte[] audio;
        private final String control;
        private final long generation;

        private Entry(byte[] audio, String control, long generation) {
            this.audio = audio;
            this.control = control;
            this.generation = generation;
        }

        boolean isAudio() {
            return audio != null;
        }

        byte[] audio() {
            return audio;
        }

        String control() {
            return control;
        }

        long generation() {
            return generation;
        }
    }

    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private int audioCount;
    private boolean closed;

    synchronized boolean offerAudio(byte[] frame, long generation) {
        if (closed || frame == null) {
            return false;
        }
        if (audioCount >= MAX_AUDIO_FRAMES) {
            dropOldestAudio();
        }
        entries.addLast(new Entry(frame, null, generation));
        audioCount++;
        notifyAll();
        return true;
    }

    synchronized boolean offerControl(String json) {
        if (closed || json == null) {
            return false;
        }
        entries.addLast(new Entry(null, json, 0L));
        notifyAll();
        return true;
    }

    /** Blocks until an entry is available or the queue is closed and drained. */
    synchronized Entry poll() throws InterruptedException {
        while (entries.isEmpty() && !closed) {
            wait();
        }
        Entry entry = entries.pollFirst();
        if (entry != null && entry.isAudio()) {
            audioCount--;
        }
        return entry;
    }

    /** Removes every queued audio frame, keeping control events. */
    synchronized int clearAudio() {
        int removed = 0;
        Iterator<Entry> iterator = entries.iterator();
        while (iterator.hasNext()) {
            if (iterator.next().isAudio()) {
                iterator.remove();
                removed++;
            }
        }
        audioCount = 0;
        return removed;
    }

    synchronized void close() {
        closed = true;
        notifyAll();
    }

    synchronized int audioSize() {
        return audioCount;
    }

    synchronized int size() {
        return entries.size();
    }

    private void dropOldestAudio() {
        Iterator<Entry> iterator = entries.iterator();
        while (iterator.hasNext()) {
            if (iterator.next().isAudio()) {
                iterator.remove();
                audioCount--;
                return;
            }
        }
    }
}

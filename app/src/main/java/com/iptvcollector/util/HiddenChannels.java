package com.iptvcollector.util;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * What the household has hidden on this box: single channels and whole
 * shelves. Keys are catalogue names and category keys, so the choice survives
 * updates, source refreshes and a change of the stream. Hidden shelves also
 * cover channels that later releases add to them. Pure, unit-testable.
 */
public final class HiddenChannels {

    /** Key in the kv table. */
    public static final String KV = "hidden_v1";

    private final Set<String> shelves = new LinkedHashSet<String>();
    private final Set<String> names = new LinkedHashSet<String>();

    /** One entry per line: "s kids" for a shelf, "c Gulli" for a channel. */
    public static HiddenChannels parse(String text) {
        HiddenChannels out = new HiddenChannels();
        if (text == null) {
            return out;
        }
        for (String line : text.split("\n")) {
            String value = line.length() > 2 ? line.substring(2).trim() : "";
            if (value.isEmpty()) {
                continue;
            }
            if (line.startsWith("s ")) {
                out.shelves.add(value);
            } else if (line.startsWith("c ")) {
                out.names.add(value);
            }
        }
        return out;
    }

    public String serialize() {
        StringBuilder sb = new StringBuilder();
        for (String s : shelves) {
            sb.append("s ").append(s).append('\n');
        }
        for (String n : names) {
            sb.append("c ").append(n).append('\n');
        }
        return sb.toString();
    }

    public boolean isEmpty() {
        return shelves.isEmpty() && names.isEmpty();
    }

    public boolean hides(String category, String name) {
        return shelves.contains(category) || names.contains(name);
    }

    public boolean hidesShelf(String category) {
        return shelves.contains(category);
    }

    public void hideShelf(String category) {
        shelves.add(category);
    }

    /** Shows everything on the shelf, single hidden channels included. */
    public void showShelf(String category, Collection<String> shelfNames) {
        shelves.remove(category);
        names.removeAll(shelfNames);
    }

    public void hideChannel(String name) {
        names.add(name);
    }

    /** From a hidden shelf only this one channel comes back. */
    public void showChannel(String category, String name, Collection<String> shelfNames) {
        if (shelves.remove(category)) {
            names.addAll(shelfNames);
        }
        names.remove(name);
    }
}

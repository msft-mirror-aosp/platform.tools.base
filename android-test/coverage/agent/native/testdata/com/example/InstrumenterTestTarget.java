/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.example;

/**
 * Instrumented by instrumenter_test.cc, whose test filter handles each method as its name says.
 *
 * <p>The test refers to lines of this file.
 */
class InstrumenterTestTarget {

    static void generated() {}

    static void user() {}

    static void ignoredCall() {
        generated();
        user();
    }

    static void ignoredBlock(boolean condition) {
        if (condition) {
            generated();
        }
        user();
    }

    static void ignoredBranch(boolean condition) {
        user();
        if (condition) {
            user();
        }
    }

    static void replacedBranches(boolean condition) {
        if (condition) {
            user();
        } else {
            user();
        }
        user();
    }

    static void allIgnored() {
        generated();
    }

    // Cases 1 and 2 share their code, and case 3 goes to the default code.
    static void sharedCases(int value) {
        switch (value) {
            case 1:
            case 2:
                user();
                break;
            case 4:
                generated();
                break;
            default:
                break;
        }
    }

    interface Action<T> {
        T invoke();
    }

    // javac gives Constant a synthetic bridge invoke(): Object that calls
    // invoke(): String.
    static final class Constant implements Action<String> {
        @Override
        public String invoke() {
            return "constant";
        }
    }

    // javac gives Color values(), valueOf(String) and a constructor that only
    // passes the name and the ordinal of a constant to the constructor of Enum.
    enum Color {
        RED,
        GREEN
    }

    // The handler of the synchronized block exits the monitor and throws the
    // exception again.
    static void synchronizedBlock(Object lock) {
        synchronized (lock) {
            user();
        }
    }

    // D8 exits the monitor of a synchronized method itself, with the same
    // handler.
    static synchronized void synchronizedMethod() {
        user();
    }

    // For an enum that another compilation unit declares, such as TimeUnit,
    // javac puts the table that maps its constants to the cases of the switch
    // into the synthetic class InstrumenterTestTarget$1, whose static
    // initializer fills it on the line of the switch.
    static int unitCode(java.util.concurrent.TimeUnit unit) {
        switch (unit) {
            case SECONDS:
                return 1;
            default:
                return 0;
        }
    }

    // javac compiles the body of the lambda into the synthetic method
    // lambda$userAction$0.
    static Runnable userAction() {
        return () -> user();
    }

    // D8 moves the code of the default methods to the companion class
    // Command$-CC when it desugars them, with the body of the lambda of later()
    // as $private$lambda$later$0, and gives DefaultCommand synthetic methods
    // that call them.
    interface Command {
        default void invoke() {
            user();
        }

        default Runnable later() {
            return () -> invoke();
        }
    }

    static final class DefaultCommand implements Command {}

    // javac compiles a switch on a String into a switch on the hash code of
    // the String, whose cases compare the String with the strings and load the
    // index of the one that matches, followed by a second switch on that
    // index, all on the line of the switch.
    static int sizeCode(String name) {
        switch (name) {
            case "small":
                return 1;
            case "medium":
                return 2;
            default:
                return 0;
        }
    }

    // javac adds a default case that throws MatchException to a switch
    // expression that covers every constant of an enum, which D8 replaces
    // with RuntimeException, on the line of the switch.
    static int colorCode(Color color) {
        return switch (color) {
            case RED -> 1;
            case GREEN -> 2;
        };
    }

    // javac gives a record toString(), hashCode(), equals(Object) and an
    // accessor for each component, which D8 rewrites. The registers of each of
    // them are all in use, so the agent grows their frames.
    record Named(String name, long id) {
        String label() {
            return name + id;
        }
    }

    // D8 compiles hashCode() of a record without components into a return of
    // 0.
    record Empty() {}

    // javac calls the accessors of a record pattern in a try block whose
    // handler throws MatchException with what they throw, which D8 replaces
    // with RuntimeException, on the line of the pattern.
    static long describe(Object o) {
        if (o instanceof Named(String name, long id)) {
            return name.length() + id;
        }
        return 0;
    }

    // javac gives the calls of both patterns one handler, on the line of the
    // second one, which D8 splits with a goto.
    static long describeBoth(Object first, Object second) {
        long sum = 0;
        if (first instanceof Named(String name, long id)) {
            sum += name.length() + id;
        }
        if (second instanceof Named(String name, long id)) {
            sum += name.length() + id;
        }
        return sum;
    }

    // javac closes the resource of a try-with-resources statement when its
    // block ends, and in a handler on the line of the statement when the block
    // throws.
    static int firstChar(String text) throws java.io.IOException {
        try (java.io.Reader reader = reader(text)) {
            return reader.read();
        }
    }

    static java.io.Reader reader(String text) {
        return text.isEmpty() ? null : new java.io.StringReader(text);
    }

    // D8 compiles the cast of castLength() into a check-cast, the only
    // instruction of its line. castFirst() has the same cast on its first line.
    static int castLength(Object value) {
        int hash = value.hashCode();
        String text = (String) value;
        return text.length() + hash;
    }

    static int castFirst(Object value) {
        String text = (String) value;
        return text.length();
    }

    // The branch of the condition goes to the try block, which starts right
    // after the label of the branch.
    static int parseUnlessEmpty(String text) {
        if (text.isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // The else branch only copies a value, so its block has no probe.
    static Object describeUnlessLast(boolean last, Object value, Object other) {
        Object result;
        if (last) {
            result = value.toString();
        } else {
            result = other;
        }
        return result;
    }

    // Like parseUnlessEmpty(), but the try block starts in the middle of a
    // line, at the first call, so there's no line number at its start.
    static int parseUnlessNull(String text) {
        try {
            return text == null ? 0 : Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // A switch on a String without default, whose breaks go to the code after
    // the switch.
    static int sizeIndex(String name) {
        int index = 0;
        switch (name) {
            case "small":
                index = 1;
                break;
            case "medium":
                index = 2;
                break;
        }
        return index;
    }

    // A synchronized method with a synchronized block on the same object,
    // which returns inside the block, and a number after it. D8 exits the
    // monitor of the method after the exit of the block and before the number
    // that each return returns.
    synchronized int nestedSynchronized(boolean early) {
        synchronized (this) {
            if (early) {
                return 1;
            }
            user();
        }
        return -1;
    }
}

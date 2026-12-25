package com.cocos.game;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class Rm64ClassicTouchTest {
    private static final int DOWN = 0, MOVE = 1, UP = 2, CANCEL_ALL = 3;
    private static final int[][] ORIGINAL_X = {
        {0, 260, 480, 703, 960}, {0, 206, 388, 570, 753, 960}, {0, 176, 327, 480, 629, 782, 960},
    };

    public static void main(String[] args) throws IOException {
        for (int keys = 4; keys <= 6; ++keys) {
            verifyProjection(keys, 0, 0, 1, 1);
            verifyProjection(keys, 0.06f, 0.15f, 0.86f, 0.92f);
            assertLane(keys, 0.25f, 0.1f, 0.75f, 1.05f, 0.26f, 1f, 0);
            assertLane(keys, 0.25f, 0.1f, 0.75f, 1.05f, 0.26f, Math.nextUp(1f), -1);
            assertLane(keys, 0.25f, 0.1f, 0.75f, 1.05f, Math.nextDown(0.25f), 0.99f, -1);
            verifyContacts(keys);
        }
        verifySuperTime();
        verifyOffscreenProjection();
        if (args.length == 1) {
            int count = 0;
            for (String row : Files.readAllLines(Paths.get(args[0]))) {
                String[] fields = row.split("\t");
                int keys = Integer.parseInt(fields[0]);
                float x = Float.parseFloat(fields[1]) / 960f, y = Float.parseFloat(fields[2]) / 640f;
                assertLane(keys, 0, 0, 1, 1, x, y, Integer.parseInt(fields[3]));
                ++count;
            }
            System.out.println("PASS_CLASSIC_TOUCH_ORIGINAL_DIFF " + count);
        }
        System.out.println("PASS_CLASSIC_TOUCH_456K boundaries+cross+shared+release+pause+cancel");
        System.out.println("PASS_CLASSIC_ST_TOUCH manual+ready+half-open+ownership+cancel+pause+reuse");
    }

    private static void verifyProjection(int keys, float left, float top, float right, float bottom) {
        final int[] boundaries = ORIGINAL_X[keys - 4];
        for (float y : new float[]{top, (top + bottom) / 2, bottom}) {
            for (int i = 0; i <= keys; ++i) {
                final float x = i == keys ? right : left + (right - left) * (boundaries[i] / 960f);
                assertLane(keys, left, top, right, bottom, x, y, i == keys ? -1 : i);
                assertLane(keys, left, top, right, bottom, Math.nextDown(x), y, i - 1);
                assertLane(keys, left, top, right, bottom, Math.nextUp(x), y, i == keys ? -1 : i);
            }
        }
        final float x = (left + right) / 2;
        assertLane(keys, left, top, right, bottom, x, Math.nextDown(top), -1);
        assertLane(keys, left, top, right, bottom, x, Math.nextUp(bottom), -1);
    }

    private static void assertLane(int keys, float left, float top, float right, float bottom,
                                   float x, float y, int expected) {
        final int actual = Rm64ClassicRound.Touches.laneAt(keys, left, top, right, bottom, x, y);
        if (actual != expected) throw new AssertionError(keys + "K x=" + x + " y=" + y + " lane=" + actual + " expected=" + expected);
    }

    private static void verifyContacts(int keys) {
        final Rm64ClassicRound.Touches touches = new Rm64ClassicRound.Touches();
        final int end = keys - 1;
        final int endMask = 1 << end;
        accept(touches, 0, 8, MOVE, 0, 8, UP, 0); // orphan edges
        accept(touches, 1, 8, DOWN, 0, 9, DOWN, 0, 9, DOWN, end);
        accept(touches, 1 | endMask, 8, MOVE, end);
        accept(touches, 1 | endMask, 10, DOWN, end, 8, UP, 0); // same-lane sibling remains
        accept(touches, 1 | endMask, 10, MOVE, -1); // no lane sample keeps the last valid contact
        accept(touches, endMask, 10, MOVE, end, 9, UP, -1);
        accept(touches, 0, 10, UP, -1); // real release outside still ends the contact
        accept(touches, 0, 5, DOWN, 0, 5, MOVE, end, 5, UP, -1);
        accept(touches, 0, 6, DOWN, end, 0, CANCEL_ALL, -1, 6, MOVE, 1);
        accept(touches, endMask, 6, DOWN, end);
        touches.clear(); // pause, focus loss or release
        accept(touches, 0, 6, MOVE, 1, 6, UP, -1);
        accept(touches, 1 << 1, 6, DOWN, 1);
        touches.retainResumeContact(6, MOVE, -1);
        if (touches.heldMask() != (1 << 1)) throw new AssertionError("transient exit dropped regrip");
        touches.retainResumeContact(6, UP, -1);
        if (touches.heldMask() != 0) throw new AssertionError("release outside must cancel regrip");
    }

    private static void verifyOffscreenProjection() {
        for (int keys = 4; keys <= 6; ++keys) {
            assertLane(keys, -1, -.5f, 2, 2, -.01f, .01f, -1);
            assertLane(keys, -1, -.5f, 2, 2, .01f, -.01f, -1);
            assertLane(keys, -1, -.5f, 2, 2, .5f, .5f, keys / 2);
            assertLane(keys, 1.3f, -.5f, 1.7f, 2, .5f, .5f, -1);
            assertLane(keys, -1, -.5f, 2, 2, 1, .5f, -1);
        }
        if (!Rm64ClassicRound.Touches.validRect(-4, -4, 6, 6) ||
                Rm64ClassicRound.Touches.validRect(Float.NaN, 0, 1, 1) ||
                Rm64ClassicRound.Touches.controlHit(-1, -1, 2, 2, -.01f, .3f) ||
                !Rm64ClassicRound.Touches.controlHit(-1, -1, 2, 2, .01f, .3f)) {
            throw new AssertionError("off-screen layout must keep contacts in the physical window");
        }
        System.out.println("PASS_CLASSIC_EDITED_PROJECTION_456K");
    }

    private static void verifySuperTime() {
        final float left = 0.06f, top = 0.15f, right = 0.86f, bottom = 0.92f;
        final float xEnd = left + (right - left) * (176f / 960f);
        final float yStart = top + (bottom - top) * (132f / 640f);
        final float yEnd = top + (bottom - top) * (400f / 640f);
        if (!Rm64ClassicRound.Touches.controlHit(left, yStart, xEnd, yEnd, left, yStart) ||
                !Rm64ClassicRound.Touches.controlHit(left, yStart, xEnd, yEnd, Math.nextDown(xEnd), Math.nextDown(yEnd)) ||
                Rm64ClassicRound.Touches.controlHit(left, yStart, xEnd, yEnd, xEnd, yStart) ||
                Rm64ClassicRound.Touches.controlHit(left, yStart, xEnd, yEnd, left, yEnd) ||
                Rm64ClassicRound.Touches.controlHit(left, yStart, xEnd, yEnd, left, Math.nextDown(yStart))) {
            throw new AssertionError("SuperTime projection must use the half-open 0,132..176,400 region");
        }
        final Rm64ClassicRound.Touches touches = new Rm64ClassicRound.Touches();
        if (touches.belongsToUi(3, DOWN, false) || touches.belongsToUi(3, MOVE, true) ||
                !touches.belongsToUi(4, DOWN, true) || !touches.belongsToUi(4, MOVE, false) ||
                !touches.belongsToUi(4, UP, false) || touches.belongsToUi(4, DOWN, false)) {
            throw new AssertionError("SuperTime must own an ID from admitted DOWN through UP");
        }
        accept(touches, 1, 3, DOWN, 0);
        if (!touches.belongsToUi(4, DOWN, true)) throw new AssertionError("second contact");
        touches.cancelUi();
        if (!touches.belongsToUi(5, DOWN, true)) throw new AssertionError("post-cancel contact");
        accept(touches, 0, 0, CANCEL_ALL, -1);
        if (touches.belongsToUi(4, MOVE, false) || !touches.belongsToUi(5, MOVE, false)) {
            throw new AssertionError("queued core cancel must not clear the new UI contact");
        }
        touches.clear();
        if (touches.belongsToUi(5, MOVE, false)) throw new AssertionError("pause clears contact ownership");
    }

    private static void accept(Rm64ClassicRound.Touches touches, int expectedMask, int... edges) {
        touches.accept(edges);
        if (touches.heldMask() != expectedMask) throw new AssertionError("held lane mask " + touches.heldMask() + " expected=" + expectedMask);
    }
}
